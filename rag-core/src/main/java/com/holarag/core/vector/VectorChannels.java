package com.holarag.core.vector;

import java.util.List;

/**
 * 向量通道集合（容灾链）。
 *
 * <p><b>为什么要包一层而不是直接用 {@code List<VectorChannel>}</b>：
 * Spring 注入 {@code List<T>} 时解析的是「容器里所有 T 类型的 bean」，
 * 而不是某个返回 List 的 bean——直接用 List 会被解析成空集合。
 * 用一个明确的类型承载，才能既表达「一组通道」又不踩这个坑。
 */
public class VectorChannels {

    private final List<VectorChannel> channels;

    public VectorChannels(List<VectorChannel> channels) {
        this.channels = channels == null ? List.of() : List.copyOf(channels);
    }

    /**
     * 通道列表（顺序即优先级）。
     */
    public List<VectorChannel> asList() {
        return channels;
    }

    public boolean isEmpty() {
        return channels.isEmpty();
    }

    public int size() {
        return channels.size();
    }
}
