package com.holarag.core.retrieval;

/**
 * 融合后的分片引用。
 *
 * @param chunkId 分片 ID
 * @param score   RRF 融合分值
 */
public record RetrievedChunk(String chunkId, double score) {
}
