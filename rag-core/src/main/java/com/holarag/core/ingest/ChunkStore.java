package com.holarag.core.ingest;

import com.holarag.core.chunking.Chunk;

import java.util.List;

/**
 * 分片存储抽象。
 *
 * <p><b>实现方必须保证原子性</b>：要么全部分片入库，要么一片都不入库。
 * 半写入的分片集合会让「解析失败不产生空分片」的语义失效——
 * 文档状态已是 PARSE_FAILED，表里却残留着可被召回的分片。
 */
public interface ChunkStore {

    /**
     * 保存分片。
     *
     * @param docId   文档 ID
     * @param version 文档版本号
     * @param chunks  分片列表
     * @return 写入结果（已入库数与被拒分片）
     */
    ChunkWriteResult save(String docId, long version, List<Chunk> chunks);
}
