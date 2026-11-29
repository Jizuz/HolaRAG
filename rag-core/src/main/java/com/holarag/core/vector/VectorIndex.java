package com.holarag.core.vector;

import java.util.List;
import java.util.Map;

/**
 * 稠密向量召回抽象（Qdrant 实现）。
 *
 * <p>过滤语义与 {@code KeywordIndex} 一致：数组字段按「任一命中」解释。
 * 实现方不得把数组过滤解释为「全部命中」（AND）——
 * 那会让无权分片进入候选池并挤占 top_k 名额，故障表现为召回率断崖下跌而非报错。
 */
public interface VectorIndex {

    /**
     * 向量召回。
     *
     * @param vector 查询向量
     * @param topK   返回条数上限
     * @param filter 前置过滤条件
     * @return 命中列表，按相似度降序；无命中返回空列表（不是错误）
     */
    List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter);

    /**
     * 批量写入分片向量（按分片标识覆盖）。
     *
     * @param points 待写入的分片向量
     */
    void upsertBatch(List<VectorPoint> points);

    /**
     * 按分片标识删除向量。
     *
     * @param chunkIds 分片标识
     */
    void deleteByIds(List<String> chunkIds);
}
