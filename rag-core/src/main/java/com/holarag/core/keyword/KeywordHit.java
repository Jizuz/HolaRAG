package com.holarag.core.keyword;

/**
 * 关键词召回命中。
 *
 * @param chunkId 分片 ID
 * @param score   BM25 相关度分值
 */
public record KeywordHit(String chunkId, double score) {
}
