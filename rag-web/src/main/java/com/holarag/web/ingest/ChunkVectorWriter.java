package com.holarag.web.ingest;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.retrieval.RetrievalOrchestrator.QueryEmbeddingProvider;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorPoint;
import com.holarag.core.vector.VectorValidator;

import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分片向量写入器。
 *
 * <p><b>先写向量、后标记</b>：{@code doc_chunk.vector_indexed} 必须在向量真正写入
 * 之后才置 1——先标记会让对账任务误判「已入向量库」，而实际向量并不存在，
 * 表现为「文档召回率莫名偏低」，极难排查（README §7.5）。
 *
 * <p><b>失败向上传播</b>：异常抛给索引消费器 → 消息不被确认 → 重投。
 * 写入本身按分片标识覆盖，重复投递不会产生重复向量。
 */
public class ChunkVectorWriter implements Consumer<ChunkIndexEvent> {

    private static final Logger log = LoggerFactory.getLogger(ChunkVectorWriter.class);

    private final QueryEmbeddingProvider embeddingProvider;
    private final VectorIndex vectorIndex;
    private final ChunkRepository chunkRepository;
    private final VectorValidator vectorValidator;
    private final int dimension;

    public ChunkVectorWriter(QueryEmbeddingProvider embeddingProvider,
                             VectorIndex vectorIndex,
                             ChunkRepository chunkRepository) {
        this(embeddingProvider, vectorIndex, chunkRepository, new VectorValidator(), 0);
    }

    public ChunkVectorWriter(QueryEmbeddingProvider embeddingProvider,
                             VectorIndex vectorIndex,
                             ChunkRepository chunkRepository,
                             VectorValidator vectorValidator,
                             int dimension) {
        this.embeddingProvider = embeddingProvider;
        this.vectorIndex = vectorIndex;
        this.chunkRepository = chunkRepository;
        this.vectorValidator = vectorValidator;
        this.dimension = dimension;
    }

    @Override
    public void accept(ChunkIndexEvent event) {
        float[] vector = embeddingProvider.embed(event.content());
        if (!vectorValidator.isValid(vector, dimension, "chunkId=" + event.chunkId())) {
            // 非法向量：丢弃并告警，<b>不写向量库、不标 vector_indexed</b>
            // ——写了会静默污染索引（召回变差但不报错），标了则对账会误判「已入向量库」
            log.warn("[VectorWriter] 向量校验不通过，分片向量被丢弃 chunkId={}", event.chunkId());
            return;
        }
        VectorPoint point = new VectorPoint(event.chunkId(), event.docId(), event.version(),
                vector, event.tenantId(), event.bizDomain(),
                event.permissionTags(), event.aclGroups());
        vectorIndex.upsertBatch(List.of(point));
        chunkRepository.markVectorIndexed(event.chunkId());
        log.info("[VectorWriter] 分片向量写入完成 chunkId={} docId={} version={}",
                event.chunkId(), event.docId(), event.version());
    }
}
