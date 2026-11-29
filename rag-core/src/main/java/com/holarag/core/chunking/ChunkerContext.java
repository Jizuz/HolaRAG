package com.holarag.core.chunking;

/**
 * 分块上下文。
 *
 * @param tenantId       租户 ID
 * @param bizDomain      业务域
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 * @param maxChunkLength 单片最大长度
 * @param overlapLength  相邻片重叠长度
 * @param minChunkLength 最小分片长度（不足则并入前一片）
 */
public record ChunkerContext(String tenantId,
                             String bizDomain,
                             java.util.List<String> permissionTags,
                             java.util.List<String> aclGroups,
                             int maxChunkLength,
                             int overlapLength,
                             int minChunkLength) {
}
