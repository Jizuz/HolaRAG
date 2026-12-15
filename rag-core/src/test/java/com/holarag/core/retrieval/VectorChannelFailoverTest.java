package com.holarag.core.retrieval;

import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 向量通道故障转移测试。
 *
 * <p>覆盖三处最容易出错、且在生产里极难排查的行为：
 * 1. <b>跨空间混查必须不可能发生</b>——备用通道的向量只能查备用通道的 collection，
 *    拿 A 模型的向量查 B 模型的 collection 不会报错，只会让召回静默变差；
 * 2. <b>切到备用通道要看得见</b>——否则「主通道长期挂着、一直用备胎」无人察觉；
 * 3. <b>全挂时降级而不是编造</b>——返回空集并标注降级。
 */
class VectorChannelFailoverTest {

    @Test
    @DisplayName("主通道不可用时切到备用通道，且只查备用通道自己的 collection")
    void primaryFailureFallsBackToSecondaryChannel() {
        StubChannel primary = new StubChannel("dashscope");
        primary.failWith = new IllegalStateException("Embedding 服务不可用");
        StubChannel secondary = new StubChannel("ollama");
        secondary.index.hits = List.of(new VectorHit("chunk-1", 0.9f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();

        RetrievalResult result = new RetrievalOrchestrator(List.of(primary, secondary), keyword)
                .retrieve("混合召回", 5, Map.of());

        // 备用通道用自己的索引命中
        assertThat(secondary.index.queries).hasSize(1);
        // 关键：主通道的 collection 一次都没被查过（没有跨空间混查）
        assertThat(primary.index.queries).isEmpty();
        assertThat(result.chunks()).extracting(RetrievedChunk::chunkId).containsExactly("chunk-1");
    }

    @Test
    @DisplayName("切到备用通道时标注降级并给出实际通道")
    void fallbackIsMarkedDegradedAndReportsActualChannel() {
        StubChannel primary = new StubChannel("dashscope");
        primary.failWith = new IllegalStateException("Embedding 服务不可用");
        StubChannel secondary = new StubChannel("ollama");
        secondary.index.hits = List.of(new VectorHit("chunk-1", 0.9f));
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of(new KeywordHit("chunk-1", 2.0d));

        RetrievalResult result = new RetrievalOrchestrator(List.of(primary, secondary), keyword)
                .retrieve("混合召回", 5, Map.of());

        assertThat(result.degraded()).isTrue();
        assertThat(result.vectorSource()).isEqualTo("ollama");
        assertThat(result.mode()).isEqualTo(RetrievalMode.BOTH);
    }

    @Test
    @DisplayName("首选通道正常时不标注降级，通道标识为首选通道")
    void primarySuccessIsNotDegraded() {
        StubChannel primary = new StubChannel("dashscope");
        primary.index.hits = List.of(new VectorHit("chunk-1", 0.9f));
        StubChannel secondary = new StubChannel("ollama");
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of(new KeywordHit("chunk-1", 2.0d));

        RetrievalResult result = new RetrievalOrchestrator(List.of(primary, secondary), keyword)
                .retrieve("混合召回", 5, Map.of());

        assertThat(result.degraded()).isFalse();
        assertThat(result.vectorSource()).isEqualTo("dashscope");
        // 首选通道成功就不该再打备用通道
        assertThat(secondary.index.queries).isEmpty();
    }

    @Test
    @DisplayName("全部通道不可用时降级为关键词通路，不返回编造结果")
    void allChannelsFailingDegradesToKeyword() {
        StubChannel primary = new StubChannel("dashscope");
        primary.failWith = new IllegalStateException("Embedding 服务不可用");
        StubChannel secondary = new StubChannel("ollama");
        secondary.failWith = new IllegalStateException("本地模型不可用");
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.hits = List.of(new KeywordHit("chunk-kw", 2.0d));

        RetrievalResult result = new RetrievalOrchestrator(List.of(primary, secondary), keyword)
                .retrieve("混合召回", 5, Map.of());

        assertThat(result.mode()).isEqualTo(RetrievalMode.KEYWORD_ONLY);
        assertThat(result.degraded()).isTrue();
        assertThat(result.vectorSource()).isNull();
        assertThat(result.chunks()).extracting(RetrievedChunk::chunkId).containsExactly("chunk-kw");
    }

    @Test
    @DisplayName("两路通道都不可用时返回空集，不编造")
    void allPathsFailingReturnsEmpty() {
        StubChannel primary = new StubChannel("dashscope");
        primary.failWith = new IllegalStateException("Embedding 服务不可用");
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();
        keyword.failWith = new IllegalStateException("ES 不可用");

        RetrievalResult result = new RetrievalOrchestrator(List.of(primary), keyword)
                .retrieve("混合召回", 5, Map.of());

        assertThat(result.mode()).isEqualTo(RetrievalMode.NONE);
        assertThat(result.chunks()).isEmpty();
        assertThat(result.degraded()).isTrue();
    }

    @Test
    @DisplayName("预算耗尽后不再向后续通道发起调用")
    void exhaustedBudgetSkipsRemainingChannels() {
        StubChannel primary = new StubChannel("dashscope");
        primary.failWith = new IllegalStateException("Embedding 服务不可用");
        StubChannel secondary = new StubChannel("ollama");
        RecordingKeywordIndex keyword = new RecordingKeywordIndex();

        long expired = System.nanoTime() - 1_000_000L;
        new RetrievalOrchestrator(List.of(primary, secondary), keyword)
                .retrieve("混合召回", 5, Map.of(), expired);

        assertThat(secondary.embedCalls).isZero();
    }

    /** 通道替身。 */
    static final class StubChannel implements VectorChannel {

        private final String id;
        private final int dimension;
        final RecordingVectorIndex index = new RecordingVectorIndex();
        RuntimeException failWith;
        int embedCalls;

        StubChannel(String id) {
            this(id, 1024);
        }

        StubChannel(String id, int dimension) {
            this.id = id;
            this.dimension = dimension;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public int dimension() {
            return dimension;
        }

        @Override
        public float[] embed(String query) {
            embedCalls++;
            if (failWith != null) {
                throw failWith;
            }
            return new float[]{0.1f, 0.2f};
        }

        @Override
        public VectorIndex index() {
            return index;
        }
    }

    /** 索引替身：记录被查询过几次、用的什么向量。 */
    static final class RecordingVectorIndex implements VectorIndex {

        final List<float[]> queries = new ArrayList<>();
        List<VectorHit> hits = List.of();

        @Override
        public List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter) {
            queries.add(vector);
            return hits;
        }

        @Override
        public void upsertBatch(List<com.holarag.core.vector.VectorPoint> points) {
        }

        @Override
        public void deleteByIds(List<String> chunkIds) {
        }
    }

    /** 关键词索引替身。 */
    static final class RecordingKeywordIndex implements KeywordIndex {

        List<KeywordHit> hits = List.of();
        RuntimeException failWith;

        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            if (failWith != null) {
                throw failWith;
            }
            return hits;
        }
    }
}
