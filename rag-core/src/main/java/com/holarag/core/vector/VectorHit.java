package com.holarag.core.vector;

/**
 * 向量召回命中。
 *
 * @param chunkId 分片 ID
 * @param score   相似度分值
 */
public record VectorHit(String chunkId, float score) {
}
