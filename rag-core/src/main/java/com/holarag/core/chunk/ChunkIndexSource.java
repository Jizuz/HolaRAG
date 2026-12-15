package com.holarag.core.chunk;

import java.util.List;

/**
 * 权威源 → 可索引分片（接口化，便于测试替身）。
 *
 * <p>ES 是<b>派生索引</b>，重建必须从权威源（MySQL）回填，不能靠索引自己。
 */
public interface ChunkIndexSource {

    /**
     * 读取当前生效（文档与分片都生效）的分片。
     *
     * @return 生效分片列表
     */
    List<IndexableChunk> loadActiveChunks();

    /**
     * 按分片标识批量读取生效分片。
     *
     * <p><b>为什么要按 ID 读</b>：回填只补缺口，不该每次把全量分片拉进内存——
     * 语料大时那是一次能拖垮数据库的查询。
     *
     * @param chunkIds 分片标识
     * @return 命中的生效分片
     */
    default List<IndexableChunk> loadChunksByIds(java.util.Collection<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return List.of();
        }
        java.util.Set<String> target = new java.util.HashSet<>(chunkIds);
        List<IndexableChunk> result = new java.util.ArrayList<>();
        for (IndexableChunk chunk : loadActiveChunks()) {
            if (target.contains(chunk.chunkId())) {
                result.add(chunk);
            }
        }
        return result;
    }
}
