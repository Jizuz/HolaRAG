package com.holarag.core.vector;

/**
 * 向量通道：一个 Embedding 提供方 + 与其向量空间<b>严格匹配</b>的索引。
 *
 * <p><b>为什么要把两者绑在一个对象里</b>：不同模型的向量空间不可比——
 * 即使维度相同（如百炼 {@code text-embedding-v3} 与本地 {@code qwen3-embedding} 都是 1024 维），
 * 用 A 模型的向量查 B 模型的 collection 也<b>不会报错</b>，只会让召回静默变差，
 * 表现为「搜得到但完全不相关」，比直接失败更难排查。
 *
 * <p>把「模型」与「collection」绑在一个对象上，这个错误在类型层面就<b>不可表达</b>：
 * 编排器拿到通道后只会用 {@link #embed(String)} 生成的向量去查 {@link #index()}。
 */
public interface VectorChannel {

    /**
     * 通道标识（用于日志、指标、审计与响应中的 {@code vector_source}）。
     */
    String id();

    /**
     * 本通道的向量维度（须与 {@link #index()} 指向的 collection 一致）。
     */
    int dimension();

    /**
     * 把查询词转为<b>本通道向量空间</b>的向量。
     *
     * @param query 查询词
     * @return 向量
     * @throws RuntimeException 调用失败（由编排器切换到下一通道）
     */
    float[] embed(String query);

    /**
     * 本通道的索引（与本通道的向量空间一一对应）。
     */
    VectorIndex index();
}
