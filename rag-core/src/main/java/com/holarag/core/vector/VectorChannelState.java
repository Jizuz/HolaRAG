package com.holarag.core.vector;

import java.util.List;

/**
 * 通道级向量写入状态。
 *
 * <p><b>为什么需要它</b>：多通道下，「这个分片有没有向量」不再是布尔值——
 * 它对每个通道各有一个答案。{@code doc_chunk.vector_indexed} 只能表达
 * 「已写入<b>至少一个</b>向量库」，无法回答「备用通道缺哪些分片」。
 *
 * <p>缺口的答案决定了容灾是否真的就绪：备用通道空着的时候，
 * 故障转移只会切到一个空索引（返回 0 条），比不做容灾更糟。
 */
public interface VectorChannelState {

    /**
     * 记录某分片已在某通道写入向量。
     *
     * @param chunkId   分片标识
     * @param channelId 通道标识
     */
    void markIndexed(String chunkId, String channelId);

    /**
     * 列出权威源中生效、但指定通道尚未写入的分片。
     *
     * @param channelId 通道标识
     * @param limit     最多返回条数
     * @return 缺失的分片标识
     */
    List<String> listMissingChunkIds(String channelId, int limit);

    /**
     * 统计某通道已索引的分片数（覆盖率指标的分母侧数据）。
     *
     * @param channelId 通道标识
     * @return 已索引分片数
     */
    long countIndexed(String channelId);
}
