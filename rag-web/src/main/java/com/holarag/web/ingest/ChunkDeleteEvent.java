package com.holarag.web.ingest;

/**
 * 分片索引删除事件（失效侧）。
 *
 * @param chunkId 分片 ID
 * @param docId   所属文档 ID
 * @param version 所属版本号
 */
public record ChunkDeleteEvent(String chunkId, String docId, long version) {
}
