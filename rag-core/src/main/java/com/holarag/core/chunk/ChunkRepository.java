package com.holarag.core.chunk;

import java.util.List;

/**
 * 分片回表（权威源读取）。
 */
public interface ChunkRepository {

    /**
     * 按分片标识批量回表。
     *
     * @param chunkIds 分片标识
     * @return 命中的分片记录；不存在的标识不出现在结果中
     */
    List<ChunkRecord> findByIds(List<String> chunkIds);

    /**
     * 标记分片已写入向量索引。
     *
     * <p><b>必须在向量真正写入之后调用</b>：先标记会让对账任务误判「已入向量库」。
     *
     * @param chunkId 分片标识
     */
    void markVectorIndexed(String chunkId);
}
