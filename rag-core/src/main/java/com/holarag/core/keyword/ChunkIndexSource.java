package com.holarag.core.keyword;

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
}
