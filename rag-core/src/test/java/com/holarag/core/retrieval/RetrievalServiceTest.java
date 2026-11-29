package com.holarag.core.retrieval;

import com.holarag.core.auth.Visibility;
import com.holarag.core.chunk.ChunkRecord;
import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索服务测试（TDD 红阶段，任务 2.5）。
 *
 * <p>回表校验的三条硬规则：
 * <ul>
 *   <li>状态非生效、版本落后、权限不满足的分片一律剔除；</li>
 *   <li>返回的正文<b>取自权威源</b>而非索引；</li>
 *   <li>被剔除的分片要有原因（可审计、可排查）。</li>
 * </ul>
 */
class RetrievalServiceTest {

    private final StubVectorIndex vectorIndex = new StubVectorIndex();
    private final StubKeywordIndex keywordIndex = new StubKeywordIndex();
    private final StubChunkRepository chunkRepository = new StubChunkRepository();

    private RetrievalService service() {
        RetrievalOrchestrator orchestrator =
                new RetrievalOrchestrator(vectorIndex, keywordIndex, query -> new float[]{0.1f});
        return new RetrievalService(orchestrator, chunkRepository, new VisibilityFilterFactory());
    }

    @Test
    @DisplayName("正文以权威源为准")
    void contentComesFromAuthoritativeSource() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(record("chunk-1", "权威源正文", "ACTIVE", 1L, 1L));

        RetrievalOutcome outcome = service().retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).hasSize(1);
        assertThat(outcome.chunks().get(0).content()).isEqualTo("权威源正文");
    }

    @Test
    @DisplayName("已失效的分片被剔除并记录原因")
    void inactiveChunkIsRejected() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(record("chunk-1", "旧正文", "DELETED", 1L, 2L));

        RetrievalOutcome outcome = service().retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected()).hasSize(1);
        assertThat(outcome.rejected().get(0).reason()).contains("失效");
    }

    @Test
    @DisplayName("版本落后的分片被剔除")
    void outdatedChunkIsRejected() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(record("chunk-1", "旧版本正文", "ACTIVE", 1L, 2L));

        RetrievalOutcome outcome = service().retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected().get(0).reason()).contains("版本");
    }

    @Test
    @DisplayName("越权分片被剔除")
    void unauthorizedChunkIsRejected() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(
                new ChunkRecord("chunk-1", "doc-1", "越权正文", "", "secret",
                        List.of("tag-x"), List.of("group-x"), 1L, "tenant-2", "ACTIVE", 1L));

        RetrievalOutcome outcome = service().retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected()).hasSize(1);
    }

    @Test
    @DisplayName("权威源中不存在的分片被剔除")
    void missingChunkIsRejected() {
        vectorIndex.hits = List.of(new VectorHit("chunk-x", 0.9f));
        chunkRepository.records = List.of();

        RetrievalOutcome outcome = service().retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected().get(0).reason()).contains("不存在");
    }

    @Test
    @DisplayName("两路召回使用同一组过滤条件")
    void bothPathsShareTheSameFilter() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        keywordIndex.hits = List.of(new KeywordHit("chunk-1", 0.8f));
        chunkRepository.records = List.of(record("chunk-1", "正文", "ACTIVE", 1L, 1L));

        service().retrieve("查询", 5, visibility());

        assertThat(vectorIndex.lastFilter).isEqualTo(keywordIndex.lastFilter);
        assertThat(vectorIndex.lastFilter).containsEntry("tenant_id", "tenant-1");
    }

    @Test
    @DisplayName("查询词超长被截断后继续检索")
    void longQueryIsTruncated() {
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(record("chunk-1", "正文", "ACTIVE", 1L, 1L));
        RetrievalService service = new RetrievalService(
                new RetrievalOrchestrator(vectorIndex, keywordIndex, query -> {
                    vectorIndex.lastQuery = query;
                    return new float[]{0.1f};
                }),
                chunkRepository, new VisibilityFilterFactory(),
                800, 10, 20000);

        service.retrieve("这是一段非常非常长的查询词内容需要被截断", 5, visibility());

        assertThat(vectorIndex.lastQuery).hasSize(10);
    }

    @Test
    @DisplayName("返回正文累计超上限时被截断")
    void totalContentIsCapped() {
        vectorIndex.hits = List.of(
                new VectorHit("chunk-1", 0.9f),
                new VectorHit("chunk-2", 0.8f));
        chunkRepository.records = List.of(
                record("chunk-1", "A".repeat(30), "ACTIVE", 1L, 1L),
                record("chunk-2", "B".repeat(30), "ACTIVE", 1L, 1L));
        RetrievalService service = new RetrievalService(
                new RetrievalOrchestrator(vectorIndex, keywordIndex, query -> new float[]{0.1f}),
                chunkRepository, new VisibilityFilterFactory(),
                800, 512, 40);

        RetrievalOutcome outcome = service.retrieve("查询", 5, visibility());

        int total = outcome.chunks().stream().mapToInt(chunk -> chunk.content().length()).sum();
        assertThat(total).isLessThanOrEqualTo(40);
    }

    @Test
    @DisplayName("时间预算耗尽时返回已召回的部分结果并标注降级")
    void exhaustedBudgetReturnsPartialResults() {
        // 向量通路耗时超过预算，关键词通路被跳过（真实环境由单依赖超时先掐断）
        vectorIndex.delayMillis = 150;
        vectorIndex.hits = List.of(new VectorHit("chunk-1", 0.9f));
        chunkRepository.records = List.of(record("chunk-1", "正文", "ACTIVE", 1L, 1L));
        RetrievalService service = new RetrievalService(
                new RetrievalOrchestrator(vectorIndex, keywordIndex, query -> new float[]{0.1f}),
                chunkRepository, new VisibilityFilterFactory(),
                100, 512, 20000);

        RetrievalOutcome outcome = service.retrieve("查询", 5, visibility());

        assertThat(outcome.chunks()).isNotEmpty();
        assertThat(outcome.degraded()).isTrue();
        assertThat(outcome.mode()).isEqualTo(RetrievalMode.VECTOR_ONLY);
    }

    private static Visibility visibility() {
        return new Visibility("user-1", "tenant-1", Set.of("hr"),
                Set.of("tag-a"), Set.of("group-a"));
    }

    private static ChunkRecord record(String chunkId, String content, String status,
                                      long version, long docVersion) {
        return new ChunkRecord(chunkId, "doc-1", content, "标题/小节", "hr",
                List.of("tag-a"), List.of("group-a"), version, "tenant-1", status, docVersion);
    }

    static final class StubChunkRepository implements ChunkRepository {
        List<ChunkRecord> records = List.of();

        @Override
        public List<ChunkRecord> findByIds(List<String> chunkIds) {
            return records;
        }

        @Override
        public void markVectorIndexed(String chunkId) {
        }
    }

    static final class StubVectorIndex implements VectorIndex {
        List<VectorHit> hits = List.of();
        Map<String, Object> lastFilter = Map.of();
        String lastQuery;
        long delayMillis;

        @Override
        public List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter) {
            this.lastFilter = filter;
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return hits;
        }

        @Override
        public void upsertBatch(List<com.holarag.core.vector.VectorPoint> points) {
        }

        @Override
        public void deleteByIds(List<String> chunkIds) {
        }
    }

    static final class StubKeywordIndex implements KeywordIndex {
        List<KeywordHit> hits = List.of();
        Map<String, Object> lastFilter = Map.of();

        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            this.lastFilter = filter;
            return hits;
        }
    }
}
