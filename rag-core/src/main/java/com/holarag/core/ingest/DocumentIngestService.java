package com.holarag.core.ingest;

import com.holarag.core.chunking.Chunk;
import com.holarag.core.chunking.Chunker;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.parsing.ContentHasher;
import com.holarag.core.parsing.DocumentParser;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.ParseException;
import com.holarag.core.parsing.ParsedDocument;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档入库编排：解析 → 切分 → 落库。
 *
 * <p><b>失败语义是本类的核心职责</b>（README §2.1）：
 * 解析失败时把文档置为 {@code PARSE_FAILED} 并记录原因，
 * <b>且不写入任何分片</b>——失败文档不得在索引里留下空内容。
 *
 * <p>失败后文档仍可重试：重试会重新执行解析，
 * 失败次数记在 {@code ingest_task.retry_count}。
 */
public class DocumentIngestService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestService.class);

    private final DocumentParserRegistry parserRegistry;
    private final ChunkerRegistry chunkerRegistry;
    private final ChunkStore chunkStore;
    private final IngestRepository ingestRepository;
    private final ContentHasher contentHasher = new ContentHasher();

    public DocumentIngestService(DocumentParserRegistry parserRegistry,
                                 ChunkerRegistry chunkerRegistry,
                                 ChunkStore chunkStore,
                                 IngestRepository ingestRepository) {
        this.parserRegistry = parserRegistry;
        this.chunkerRegistry = chunkerRegistry;
        this.chunkStore = chunkStore;
        this.ingestRepository = ingestRepository;
    }

    /**
     * 执行一次入库。
     *
     * @return 入库结果；失败时 status 为 {@code PARSE_FAILED}，reason 为失败原因
     */
    public IngestResult ingest(IngestRequest request) {
        String docId = request.docId();
        ingestRepository.markParsing(docId);
        ingestRepository.beginTask(docId, request.version(), IngestRepository.TASK_PARSE);
        try {
            DocumentParser parser = parserRegistry.resolve(request.docType());
            ParsedDocument parsed = parser.parse(request.source(), request.parseContext());

            Chunker chunker = chunkerRegistry.resolve(parsed.docType());
            List<Chunk> chunks = chunker.split(parsed, request.chunkerContext());

            ingestRepository.beginTask(docId, request.version(), IngestRepository.TASK_CHUNK);
            ChunkWriteResult writeResult = chunkStore.save(docId, request.version(), chunks);
            if (writeResult.rejected().isEmpty()) {
                ingestRepository.completeTask(docId, request.version(), IngestRepository.TASK_CHUNK);
            } else {
                // 被拒分片不入库，但原因必须落库——否则「少了一部分数据」这件事只有日志知道
                ingestRepository.recordChunkRejection(docId, request.version(),
                        joinReasons(writeResult.rejected()));
            }

            String contentHash = contentHasher.hash(parsed.content());
            ingestRepository.markActive(docId, contentHash);
            ingestRepository.completeTask(docId, request.version(), IngestRepository.TASK_PARSE);

            log.info("[Ingest] 入库完成 docId={} chunks={} rejected={}",
                    docId, writeResult.accepted(), writeResult.rejected().size());
            return new IngestResult(docId, IngestResult.STATUS_ACTIVE, null,
                    writeResult.accepted(), writeResult.rejected().size(), contentHash);
        } catch (ParseException e) {
            return fail(docId, request.version(), formatReason(e));
        } catch (RuntimeException e) {
            // 解析/切分/落库过程中的非受检异常同样按失败处理，
            // 否则文档会永远停留在 PARSING，既不可检索也不可重试。
            log.error("[Ingest] 入库异常 docId={}: {}", docId, e.getMessage(), e);
            return fail(docId, request.version(),
                    ParseException.Reason.PARSE_ERROR.name() + ": " + e.getMessage());
        }
    }

    /**
     * 失败路径：置 PARSE_FAILED、记录原因与失败次数，<b>不写分片</b>。
     */
    private IngestResult fail(String docId, long version, String reason) {
        ingestRepository.markParseFailed(docId, reason);
        ingestRepository.failTask(docId, version, IngestRepository.TASK_PARSE, reason);
        return new IngestResult(docId, IngestResult.STATUS_PARSE_FAILED, reason, 0);
    }

    /**
     * 汇总被拒分片的原因。
     */
    private static String joinReasons(List<ChunkWriteResult.RejectedChunk> rejected) {
        StringBuilder reasons = new StringBuilder();
        for (ChunkWriteResult.RejectedChunk chunk : rejected) {
            if (reasons.length() > 0) {
                reasons.append("； ");
            }
            reasons.append(chunk.reason());
        }
        return reasons.toString();
    }

    /**
     * 失败原因文本：带上原因分类，便于运营侧按类别分流
     * （如 EMPTY_CONTENT → 待 OCR 队列）。
     */
    private static String formatReason(ParseException e) {
        return e.reason().name() + ": " + e.getMessage();
    }
}
