package com.holarag.web.audit;

import java.util.List;

/**
 * 检索审计记录。
 *
 * @param traceId            全链路追踪 ID
 * @param appId              调用方应用 ID
 * @param userId             用户 ID
 * @param tenantId           租户 ID
 * @param queryText          原始查询（截断后落库）
 * @param queryHash          查询哈希（用于不落原文时的关联）
 * @param vectorCandidates   向量通路候选数
 * @param keywordCandidates  关键词通路候选数
 * @param afterFilterCount   回表校验后存活数
 * @param filteredChunkIds   被剔除的分片及原因
 * @param returnedChunkIds   最终返回的分片
 * @param returnedCount      返回条数
 * @param degraded           是否降级
 * @param mode               实际生效的召回通路
 * @param latencyMs          总耗时（毫秒）
 * @param vectorSource       实际生效的向量通道标识（向量通路未生效时为 null）
 */
public record AuditRecord(String traceId,
                           String appId,
                           String userId,
                           String tenantId,
                           String queryText,
                           String queryHash,
                           int vectorCandidates,
                           int keywordCandidates,
                           int afterFilterCount,
                           List<RejectedEntry> filteredChunkIds,
                           List<String> returnedChunkIds,
                           int returnedCount,
                           boolean degraded,
                           String mode,
                           long latencyMs,
                           String vectorSource) {

    /**
     * 被剔除的分片及原因。
     *
     * @param chunkId 分片 ID
     * @param reason  剔除原因
     */
    public record RejectedEntry(String chunkId, String reason) {
    }
}
