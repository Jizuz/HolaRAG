package com.holarag.core.keyword;

/**
 * Elasticsearch 命中记录。
 *
 * @param chunkId 分片 ID（取自 ES 文档的 {@code _id}）
 * @param score   相关度分值
 */
public record EsHit(String chunkId, double score) {
}
