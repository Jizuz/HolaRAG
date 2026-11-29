package com.holarag.web.ingest;

import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentIngestService;
import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;

import io.github.resilience4j.bulkhead.annotation.Bulkhead;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档入库流水线：解析切分落库 → 旧版本失效 → 索引事件投递。
 *
 * <p><b>顺序不可换</b>：
 * <ol>
 *   <li>先失效旧版本分片（权威源置 DELETED），再删索引——
 *       反过来会留下「状态 ACTIVE 但索引已删」的空洞，表现为搜不到而非报错；</li>
 *   <li>删除事件先于写入事件投递——避免新旧版本同时可被召回。</li>
 * </ol>
 */
public class DocumentIngestPipeline {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestPipeline.class);

    private final DocumentIngestService ingestService;
    private final ChunkLifecycleRepository lifecycleRepository;
    private final ChunkIndexEventPublisher indexPublisher;

    public DocumentIngestPipeline(DocumentIngestService ingestService,
                                  ChunkLifecycleRepository lifecycleRepository,
                                  ChunkIndexEventPublisher indexPublisher) {
        this.ingestService = ingestService;
        this.lifecycleRepository = lifecycleRepository;
        this.indexPublisher = indexPublisher;
    }

    /**
     * 执行一次入库。
     *
     * @return 入库结果；解析失败时不做失效与索引投递
     */
    @Bulkhead(name = "ingest")
    public IngestResult run(IngestRequest request) {
        IngestResult result = ingestService.ingest(request);
        if (!IngestResult.STATUS_ACTIVE.equals(result.status())) {
            // 失败文档不产生分片，也不投递索引事件
            return result;
        }

        String docId = request.docId();
        long version = request.version();

        // ① 旧版本分片失效（权威源先行）
        List<String> invalidated = lifecycleRepository.invalidateOlderVersions(docId, version);
        if (!invalidated.isEmpty()) {
            List<ChunkDeleteEvent> deleteEvents = new ArrayList<>(invalidated.size());
            for (String chunkId : invalidated) {
                deleteEvents.add(new ChunkDeleteEvent(chunkId, docId, version));
            }
            indexPublisher.publishDelete(deleteEvents);
        }

        // ② 内容级去重：同租户已有相同正文的生效文档 → 不重复入索引
        String tenantId = request.chunkerContext() == null
                ? null : request.chunkerContext().tenantId();
        String contentHash = result.contentHash();
        if (contentHash != null && tenantId != null
                && lifecycleRepository.existsActiveDocumentByContentHash(tenantId, contentHash, docId)) {
            log.info("[IngestPipeline] 内容重复，跳过索引投递 docId={} contentHash={}", docId, contentHash);
            return result;
        }

        // ③ 新版本分片投递索引事件
        List<ChunkLifecycleRepository.ChunkRow> rows =
                lifecycleRepository.findChunks(docId, version);
        if (!rows.isEmpty()) {
            List<ChunkIndexEvent> upsertEvents = new ArrayList<>(rows.size());
            for (ChunkLifecycleRepository.ChunkRow row : rows) {
                upsertEvents.add(new ChunkIndexEvent(row.chunkId(), docId, version,
                        row.content(), row.tenantId(), row.bizDomain(),
                        row.permissionTags(), row.aclGroups()));
            }
            indexPublisher.publishUpsert(upsertEvents);
        }

        log.info("[IngestPipeline] 流水线完成 docId={} version={} chunks={} invalidated={}",
                docId, version, rows.size(), invalidated.size());
        return result;
    }
}
