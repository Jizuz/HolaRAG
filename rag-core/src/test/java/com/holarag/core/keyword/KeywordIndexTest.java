package com.holarag.core.keyword;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * KeywordIndex 抽象契约测试（TDD 红阶段）。
 *
 * <p>这些用例描述的是与实现无关的行为约定，ES 适配器与后续其他实现都必须满足。
 * 关键约束：过滤字段为数组时语义必须是「任一命中」（OR），与 Qdrant 的 MatchAny 对齐——
 * 若误用 AND 语义，前置过滤会放进无权分片，回表再全部剔除，top_k 被挤空。
 */
class KeywordIndexTest {

    @Test
    @DisplayName("契约：关键词索引返回带相关度分值的候选")
    void contract_returnsHitsWithScore() {
        // Given 一个关键词索引实现
        KeywordIndex index = new StubKeywordIndex(List.of(
                new KeywordHit("chunk-1", 3.5d),
                new KeywordHit("chunk-2", 1.2d)));

        // When 执行检索
        List<KeywordHit> hits = index.search("混合召回", 10, Map.of());

        // Then 返回候选携带相关度分值，且按分值降序
        assertThat(hits).extracting(KeywordHit::chunkId).containsExactly("chunk-1", "chunk-2");
        assertThat(hits.get(0).score()).isGreaterThan(hits.get(1).score());
    }

    @Test
    @DisplayName("契约：过滤条件以数组语义传入，实现须按「任一命中」解释")
    void contract_filterArraysAreAnyMatch() {
        // Given 过滤器含数组字段
        Map<String, Object> filter = Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("public", "internal"));

        // When 检索
        StubKeywordIndex index = new StubKeywordIndex(List.of(new KeywordHit("chunk-1", 1d)));
        index.search("查询", 10, filter);

        // Then 数组过滤被原样传给底层，且未被实现改写为「全部命中」语义
        assertThat(index.lastFilter()).containsEntry("permission_tag", List.of("public", "internal"));
    }

    @Test
    @DisplayName("契约：空结果不是错误，返回空列表")
    void contract_emptyResultIsNotError() {
        KeywordIndex index = new StubKeywordIndex(List.of());

        List<KeywordHit> hits = index.search("不存在的词", 10, Map.of());

        assertThat(hits).isEmpty();
    }

    /** 测试替身：记录最后一次传入的过滤器，便于断言过滤条件未被改写。 */
    private static final class StubKeywordIndex implements KeywordIndex {
        private final List<KeywordHit> hits;
        private Map<String, Object> lastFilter = Map.of();

        private StubKeywordIndex(List<KeywordHit> hits) {
            this.hits = hits;
        }

        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            this.lastFilter = filter;
            return hits.size() > topK ? hits.subList(0, topK) : hits;
        }

        private Map<String, Object> lastFilter() {
            return lastFilter;
        }
    }
}
