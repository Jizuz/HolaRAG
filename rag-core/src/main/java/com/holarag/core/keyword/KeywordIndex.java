package com.holarag.core.keyword;

import java.util.List;
import java.util.Map;

/**
 * 关键词召回抽象，与 {@code VectorIndex} 对称。
 *
 * <p>V1.0 实现为 {@code EsKeywordIndex}（Elasticsearch BM25）。业务代码只依赖本接口，
 * 更换底层检索引擎不影响调用方。
 *
 * <p><b>过滤语义约定</b>：过滤字段为数组时，语义固定为「任一命中」（OR），
 * 与 Qdrant 的 {@code MatchAny} 对齐。实现方不得把数组过滤解释为「全部命中」（AND）——
 * 那会让无权分片进入候选池并挤占 top_k 名额，故障表现为召回率断崖下跌而非报错。
 */
public interface KeywordIndex {

    /**
     * 关键词召回。
     *
     * @param query  查询词
     * @param topK   返回条数上限
     * @param filter 过滤条件；数组字段按「任一命中」解释
     * @return 命中列表，按相关度降序；无命中返回空列表（不是错误）
     */
    List<KeywordHit> search(String query, int topK, Map<String, Object> filter);
}
