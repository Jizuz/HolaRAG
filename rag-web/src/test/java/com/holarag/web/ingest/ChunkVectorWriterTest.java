package com.holarag.web.ingest;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.retrieval.RetrievalOrchestrator.QueryEmbeddingProvider;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorPoint;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 分片向量写入测试（TDD 红阶段）。
 *
 * <p>写入链路：<b>分片正文 → Embedding → 向量库 → 标记 vector_indexed=1</b>。
 * 标记必须在向量真正写入之后——先标记会让对账任务误判「已入向量库」，
 * 而实际向量并不存在（表现为「文档召回率莫名偏低」，极难排查）。
 */
class ChunkVectorWriterTest {

    private final RecordingVectorIndex vectorIndex = new RecordingVectorIndex();
    private final RecordingChunkRepository chunkRepository = new RecordingChunkRepository();
    private final StubEmbeddingProvider embedding = new StubEmbeddingProvider();

    @Test
    @DisplayName("向量写入后标记 vector_indexed")
    void vectorIsWrittenAndMarked() {
        ChunkVectorWriter writer = new ChunkVectorWriter(embedding, vectorIndex, chunkRepository);
        ChunkIndexEvent event = new ChunkIndexEvent("chunk-1", "doc-1", 1L,
                "分片正文", "tenant-1", "hr", List.of("tag-a"), List.of("group-a"));

        writer.accept(event);

        assertThat(vectorIndex.upserted).hasSize(1);
        VectorPoint point = vectorIndex.upserted.get(0);
        assertThat(point.chunkId()).isEqualTo("chunk-1");
        assertThat(point.docId()).isEqualTo("doc-1");
        assertThat(point.version()).isEqualTo(1L);
        assertThat(point.tenantId()).isEqualTo("tenant-1");
        assertThat(point.bizDomain()).isEqualTo("hr");
        assertThat(point.permissionTags()).containsExactly("tag-a");
        assertThat(point.aclGroups()).containsExactly("group-a");
        assertThat(point.vector()).containsExactly(0.1f, 0.2f);

        assertThat(chunkRepository.marked).containsExactly("chunk-1");
    }

    @Test
    @DisplayName("Embedding 失败时不标记 vector_indexed")
    void embeddingFailureLeavesChunkUnmarked() {
        embedding.failWith = new IllegalStateException("Embedding 服务不可用");
        ChunkVectorWriter writer = new ChunkVectorWriter(embedding, vectorIndex, chunkRepository);

        assertThatThrownBy(() -> writer.accept(new ChunkIndexEvent("chunk-1", "doc-1", 1L,
                "分片正文", "tenant-1", "hr", List.of(), List.of())))
                .isInstanceOf(IllegalStateException.class);

        assertThat(vectorIndex.upserted).isEmpty();
        assertThat(chunkRepository.marked).isEmpty();
    }

    @Test
    @DisplayName("向量写入失败时不标记 vector_indexed")
    void vectorFailureLeavesChunkUnmarked() {
        vectorIndex.failWith = new IllegalStateException("向量库不可用");
        ChunkVectorWriter writer = new ChunkVectorWriter(embedding, vectorIndex, chunkRepository);

        assertThatThrownBy(() -> writer.accept(new ChunkIndexEvent("chunk-1", "doc-1", 1L,
                "分片正文", "tenant-1", "hr", List.of(), List.of())))
                .isInstanceOf(IllegalStateException.class);

        assertThat(chunkRepository.marked).isEmpty();
    }

    @Test
    @DisplayName("非法向量被丢弃——不写向量库、不标 vector_indexed、不抛异常")
    void invalidVectorIsDiscarded() {
        embedding.vector = new float[]{Float.NaN, 0.2f};
        ChunkVectorWriter writer = new ChunkVectorWriter(embedding, vectorIndex, chunkRepository,
                new com.holarag.core.vector.VectorValidator(), 2);

        writer.accept(new ChunkIndexEvent("chunk-1", "doc-1", 1L,
                "分片正文", "tenant-1", "hr", List.of(), List.of()));

        assertThat(vectorIndex.upserted).isEmpty();
        assertThat(chunkRepository.marked).isEmpty();
    }

    static final class StubEmbeddingProvider implements QueryEmbeddingProvider {
        RuntimeException failWith;
        float[] vector = new float[]{0.1f, 0.2f};

        @Override
        public float[] embed(String query) {
            if (failWith != null) {
                throw failWith;
            }
            return vector;
        }
    }

    static final class RecordingVectorIndex implements VectorIndex {

        private final List<VectorPoint> upserted = new ArrayList<>();
        private final List<String> deleted = new ArrayList<>();
        RuntimeException failWith;

        @Override
        public List<com.holarag.core.vector.VectorHit> query(float[] vector, int topK,
                                                              java.util.Map<String, Object> filter) {
            return List.of();
        }

        @Override
        public void upsertBatch(List<VectorPoint> points) {
            if (failWith != null) {
                throw failWith;
            }
            upserted.addAll(points);
        }

        @Override
        public void deleteByIds(List<String> chunkIds) {
            deleted.addAll(chunkIds);
        }
    }

    static final class RecordingChunkRepository implements ChunkRepository {

        private final List<String> marked = new ArrayList<>();

        @Override
        public List<com.holarag.core.chunk.ChunkRecord> findByIds(List<String> chunkIds) {
            return List.of();
        }

        @Override
        public void markVectorIndexed(String chunkId) {
            marked.add(chunkId);
        }
    }
}
