package com.holarag.core.retrieval;

import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 检索编排测试（TDD 红阶段）。
 *
 * <p>覆盖三处最容易出错且难以在生产排查的行为：
 * 1. 两路召回的过滤条件必须同构——任一路漏掉权限过滤，无权内容会挤占 top_k；
 * 2. 单字中文 query 不得返回空集，须降级为纯向量并标注降级；
 * 3. RRF 融合按标准公式排序。
 */
class RetrievalOrchestratorTest {

    @Test
    @DisplayName("两路召回施加同一组过滤条件")
    void bothPathsReceiveIdenticalFilter() {
        // Given 两路召回各自记录收到的过滤器
        RecordingVectorIndex vector = new RecordingVectorIndex();
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(vector, keyword);

        // When 执行检索
        Map<String, Object> filter = Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("public"));
        orchestrator.retrieve("混合召回", 5, filter);

        // Then 两路收到的过滤条件完全一致
        assertThat(vector.lastFilter).isEqualTo(filter);
        assertThat(keyword.lastFilter).isEqualTo(filter);
    }

    @Test
    @DisplayName("单字中文 query 降级为纯向量并标注降级，不返回空集")
    void singleCharQueryDegradesToVectorOnly() {
        // Given 向量通路有命中，关键词通路无命中
        RecordingVectorIndex vector = new RecordingVectorIndex();
        vector.hits = List.of(new VectorHit("chunk-1", 0.9f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of();
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(vector, keyword);

        // When 以单字 query 检索
        RetrievalResult result = orchestrator.retrieve("混", 5, Map.of());

        // Then 结果非空，且标注为降级 + 纯向量模式
        assertThat(result.chunks()).isNotEmpty();
        assertThat(result.degraded()).isTrue();
        assertThat(result.mode()).isEqualTo(RetrievalMode.VECTOR_ONLY);
    }

    @Test
    @DisplayName("多字 query 在两路均有命中时返回融合结果且不降级")
    void multiCharQueryFusesBothPaths() {
        RecordingVectorIndex vector = new RecordingVectorIndex();
        vector.hits = List.of(new VectorHit("chunk-1", 0.9f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of(new KeywordHit("chunk-1", 2.0d), new KeywordHit("chunk-2", 1.0d));
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(vector, keyword);

        RetrievalResult result = orchestrator.retrieve("混合召回", 5, Map.of());

        assertThat(result.chunks()).hasSize(2);
        assertThat(result.degraded()).isFalse();
        assertThat(result.mode()).isEqualTo(RetrievalMode.BOTH);
    }

    @Test
    @DisplayName("Embedding 不可用时降级为关键词召回——正是凭证失效时走的路径")
    void embeddingFailureDegradesToKeywordOnly() {
        RecordingKeywordIndex keywordIndex = new RecordingKeywordIndex();
        keywordIndex.hits = List.of(new KeywordHit("chunk-1", 0.8f));
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(
                new RecordingVectorIndex(), keywordIndex, query -> {
                    throw new IllegalStateException("Embedding 服务返回 HTTP 401");
                });

        RetrievalResult result = orchestrator.retrieve("制度", 5, Map.of());

        assertThat(result.mode()).isEqualTo(RetrievalMode.KEYWORD_ONLY);
        assertThat(result.degraded()).isTrue();
        assertThat(result.chunks()).isNotEmpty();
    }

    @Test
    @DisplayName("关键词通路不可用时降级为纯向量")
    void keywordPathFailureDegradesToVector() {
        RecordingVectorIndex vector = new RecordingVectorIndex();
        vector.hits = List.of(new VectorHit("chunk-1", 0.9f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.failWith = new IllegalStateException("es unavailable");
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(vector, keyword);

        RetrievalResult result = orchestrator.retrieve("混合召回", 5, Map.of());

        assertThat(result.chunks()).isNotEmpty();
        assertThat(result.degraded()).isTrue();
        assertThat(result.mode()).isEqualTo(RetrievalMode.VECTOR_ONLY);
    }

    @Test
    @DisplayName("RRF 融合按 1/(k+rank) 计算，k 取标准值 60")
    void rrfUsesStandardFormula() {
        // Given 两路都命中同一分片，且该分片在两路排名相同
        RecordingVectorIndex vector = new RecordingVectorIndex();
        vector.hits = List.of(new VectorHit("chunk-1", 0.5f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of(new KeywordHit("chunk-1", 0.5d));
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(vector, keyword);

        RetrievalResult result = orchestrator.retrieve("混合召回", 5, Map.of());

        // Then 融合分 = 1/61 + 1/61
        double expected = 1.0d / 61 + 1.0d / 61;
        assertThat(result.chunks().get(0).score())
                .isCloseTo(expected, org.assertj.core.data.Offset.offset(1e-9));
    }

    private static final class RecordingVectorIndex implements VectorIndex {
        List<VectorHit> hits = List.of();
        Map<String, Object> lastFilter = Map.of();

        @Override
        public List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter) {
            this.lastFilter = filter;
            return hits;
        }

        @Override
        public void upsertBatch(List<com.holarag.core.vector.VectorPoint> points) {
        }

        @Override
        public void deleteByIds(List<String> chunkIds) {
        }
    }

    private static final class RecordingKeywordIndex implements KeywordIndex {
        List<KeywordHit> hits = List.of();
        Map<String, Object> lastFilter = Map.of();
        RuntimeException failWith;

        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            this.lastFilter = filter;
            if (failWith != null) {
                throw failWith;
            }
            return hits;
        }
    }
}
