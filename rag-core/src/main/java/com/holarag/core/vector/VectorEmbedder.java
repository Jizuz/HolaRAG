package com.holarag.core.vector;

/**
 * 查询向量化。
 *
 * <p>失败即抛异常——调用方（编排器）据此切换到下一个向量通道。
 * 实现方 SHALL NOT 在失败时返回零向量或编造的向量。
 */
@FunctionalInterface
public interface VectorEmbedder {

    /**
     * 把查询词转为向量。
     *
     * @param query 查询词
     * @return 向量
     * @throws RuntimeException 调用失败（超时、鉴权失败、服务不可用等）
     */
    float[] embed(String query);
}
