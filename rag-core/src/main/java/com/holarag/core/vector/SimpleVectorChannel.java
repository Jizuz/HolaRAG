package com.holarag.core.vector;

import java.util.Objects;

/**
 * 由「向量化函数 + 索引」组装的向量通道。
 *
 * <p>用于把既有的 {@code (QueryEmbeddingProvider, VectorIndex)} 组合适配成通道，
 * 以及单元测试里构造替身。
 */
public class SimpleVectorChannel implements VectorChannel {

    private final String id;
    private final int dimension;
    private final VectorEmbedder embedder;
    private final VectorIndex index;

    public SimpleVectorChannel(String id, int dimension, VectorEmbedder embedder, VectorIndex index) {
        this.id = Objects.requireNonNull(id, "通道标识不能为空");
        this.dimension = dimension;
        this.embedder = Objects.requireNonNull(embedder, "向量化实现不能为空");
        this.index = Objects.requireNonNull(index, "向量索引不能为空");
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
        return embedder.embed(query);
    }

    @Override
    public VectorIndex index() {
        return index;
    }

    @Override
    public String toString() {
        return "VectorChannel[" + id + ", dim=" + dimension + "]";
    }
}
