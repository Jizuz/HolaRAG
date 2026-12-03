package com.holarag.core.keyword;

import java.util.List;

/**
 * 可索引分片（权威源 → ES 文档的中间形态）。
 *
 * @param chunkId       分片 ID
 * @param docId         文档 ID
 * @param version       文档版本
 * @param content       分片正文
 * @param tenantId      租户
 * @param bizDomain     业务域
 * @param permissionTags 权限标签（OR 维度）
 * @param aclGroups     授权组（强约束维度）
 */
public record IndexableChunk(String chunkId,
                             String docId,
                             long version,
                             String content,
                             String tenantId,
                             String bizDomain,
                             List<String> permissionTags,
                             List<String> aclGroups) {
}
