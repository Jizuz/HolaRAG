package com.holarag.core.chunking;

import java.util.List;

/**
 * 分片产物。
 *
 * <p>元数据字段对应 {@code doc_chunk} 表列（README §2.2 / §2.8）。
 *
 * @param content        分片正文
 * @param chunkStrategy  分块策略名称
 * @param docType        文档类型
 * @param headingPath    章节路径
 * @param tenantId       租户 ID
 * @param bizDomain      业务域
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 */
public record Chunk(String content,
                    String chunkStrategy,
                    String docType,
                    String headingPath,
                    String tenantId,
                    String bizDomain,
                    List<String> permissionTags,
                    List<String> aclGroups) {

    public Chunk {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
        headingPath = headingPath == null ? "" : headingPath;
    }

    /**
     * 权限相关字段是否齐备。
     *
     * <p>缺 {@code tenant_id} 或 {@code acl_group} 的分片 SHALL 被拒绝入库——
     * 否则该分片无法参与权限过滤，只能作为不可检索数据存在（README §2.1）。
     *
     * @return true 表示可入库
     */
    public boolean hasCompletePermissionFields() {
        return tenantId != null && !tenantId.isBlank()
                && !aclGroups.isEmpty();
    }
}
