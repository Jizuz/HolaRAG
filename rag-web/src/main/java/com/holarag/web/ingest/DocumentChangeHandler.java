package com.holarag.web.ingest;

import com.holarag.common.DocumentOperation;
import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.parsing.DocumentSource;
import com.holarag.core.parsing.ParseContext;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.web.config.IngestProperties;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档变更事件处理：组装解析请求并投递到入库执行器。
 *
 * <p><b>消费线程不做重活</b>：这里只组装请求并投递，随即返回让消费线程确认消息；
 * 真正的解析在 {@code ingestExecutor} 上进行（design D7）。
 * 执行器队列满时抛 {@code RejectedExecutionException} → 消息不被确认 → 交由 Broker 重投。
 */
public class DocumentChangeHandler {

    private static final Logger log = LoggerFactory.getLogger(DocumentChangeHandler.class);

    /** 文档状态：已删除。 */
    private static final String STATUS_DELETED = "DELETED";

    private final DocumentMetadataRepository metadataRepository;
    private final DocumentObjectStore objectStore;
    private final DocumentIngestDispatcher dispatcher;
    private final IngestProperties properties;
    private final ChunkIndexEventPublisher indexPublisher;
    private final ChunkLifecycleRepository chunkLifecycleRepository;

    public DocumentChangeHandler(DocumentMetadataRepository metadataRepository,
                                 DocumentObjectStore objectStore,
                                 DocumentIngestDispatcher dispatcher,
                                 IngestProperties properties,
                                 ChunkIndexEventPublisher indexPublisher,
                                 ChunkLifecycleRepository chunkLifecycleRepository) {
        this.metadataRepository = metadataRepository;
        this.objectStore = objectStore;
        this.dispatcher = dispatcher;
        this.properties = properties;
        this.indexPublisher = indexPublisher;
        this.chunkLifecycleRepository = chunkLifecycleRepository;
    }

    /**
     * 处理一个文档变更事件。
     *
     * @param payload 事件载荷
     * @return 解析完成后的 future
     */
    public CompletableFuture<IngestResult> handle(TxMessagePayload payload) {
        Optional<DocumentMetadataRepository.IngestRecord> found =
                metadataRepository.findForIngest(payload.docId());
        if (found.isEmpty()) {
            log.warn("[ChangeHandler] 文档不存在，忽略事件 docId={}", payload.docId());
            return CompletableFuture.completedFuture(
                    new IngestResult(payload.docId(), "SKIPPED", "文档不存在", 0));
        }
        DocumentMetadataRepository.IngestRecord record = found.get();

        // 过期事件直接丢弃：不得用旧内容覆盖新版本（README §2.5.1）
        if (payload.version() < record.version()) {
            log.info("[ChangeHandler] 事件版本过期，丢弃 docId={} eventVersion={} currentVersion={}",
                    payload.docId(), payload.version(), record.version());
            return CompletableFuture.completedFuture(
                    new IngestResult(payload.docId(), "SKIPPED", "事件版本过期", 0));
        }

        // 删除事件：清理索引侧的分片，不进入解析流程
        if (DocumentOperation.DELETE.equals(payload.operation())) {
            return handleDelete(payload, record);
        }

        // 写入事件不得复活已删除的文档：删除后其分片已全部失效，
        // 此时再跑一遍入库只会产出一批「文档已删、索引有内容」的错位数据
        if (STATUS_DELETED.equals(record.status())) {
            log.info("[ChangeHandler] 文档已删除，丢弃写入事件 docId={}", payload.docId());
            return CompletableFuture.completedFuture(
                    new IngestResult(payload.docId(), "SKIPPED", "文档已删除", 0));
        }

        InputStream content = objectStore.open(record.objectKey());
        ChunkerContext chunkerContext = new ChunkerContext(
                record.tenantId(), record.bizDomain(), record.permissionTags(), record.aclGroups(),
                properties.getMaxChunkLength(), properties.getOverlapLength(),
                properties.getMinChunkLength());
        ParseContext parseContext = new ParseContext(
                properties.getMaxPages(), properties.getMaxCells(), properties.getMaxContentBytes());
        IngestRequest request = new IngestRequest(
                record.docId(), payload.version(), record.docType(),
                new DocumentSource(fileNameOf(record.objectKey()), content),
                parseContext, chunkerContext);

        try {
            return dispatcher.submit(request);
        } catch (RuntimeException e) {
            // 队列满等失败：关流并向上抛，消息不被确认 → Broker 重投
            closeQuietly(content);
            throw e;
        }
    }

    /**
     * 处理删除事件：为该文档的全部分片投递删除事件。
     *
     * <p><b>文档已非删除态则跳过</b>：说明文档已被恢复或再次编辑，
     * 此时清理索引会把刚恢复的内容从索引里抹掉——表现为「搜不到」而非报错。
     */
    private CompletableFuture<IngestResult> handleDelete(TxMessagePayload payload,
                                                         DocumentMetadataRepository.IngestRecord record) {
        if (!STATUS_DELETED.equals(record.status())) {
            log.info("[ChangeHandler] 文档已非删除态，删除事件过期 docId={} status={}",
                    record.docId(), record.status());
            return CompletableFuture.completedFuture(
                    new IngestResult(record.docId(), "SKIPPED", "删除事件过期", 0));
        }
        List<String> chunkIds = chunkLifecycleRepository.findChunkIds(record.docId());
        if (!chunkIds.isEmpty()) {
            List<ChunkDeleteEvent> events = new ArrayList<>(chunkIds.size());
            for (String chunkId : chunkIds) {
                events.add(new ChunkDeleteEvent(chunkId, record.docId(), payload.version()));
            }
            indexPublisher.publishDelete(events);
            log.info("[ChangeHandler] 删除事件已投递索引清理 docId={} chunks={}",
                    record.docId(), chunkIds.size());
        }
        return CompletableFuture.completedFuture(
                new IngestResult(record.docId(), STATUS_DELETED, null, 0));
    }

    /**
     * 从对象键取文件名（供类型判定使用）。
     */
    private static String fileNameOf(String objectKey) {
        if (objectKey == null) {
            return "document";
        }
        int slash = objectKey.lastIndexOf('/');
        return slash >= 0 && slash < objectKey.length() - 1
                ? objectKey.substring(slash + 1)
                : objectKey;
    }

    private static void closeQuietly(InputStream stream) {
        try {
            stream.close();
        } catch (Exception e) {
            // 尽力而为
        }
    }
}
