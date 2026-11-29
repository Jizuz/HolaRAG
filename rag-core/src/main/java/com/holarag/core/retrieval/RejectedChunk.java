package com.holarag.core.retrieval;

/**
 * 被回表校验剔除的分片。
 *
 * @param chunkId 分片 ID
 * @param reason  剔除原因
 */
public record RejectedChunk(String chunkId, String reason) {
}
