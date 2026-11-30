package com.holarag.core.admin;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 知识库管理面的文档视图。
 *
 * <p>与 {@code DocumentMetadataRepository.DocumentMetadata} 的区别：后者是入库链路的
 * 内部视图（只要够跑解析即可），本视图面向运营后台——带标题、归属部门、权限字段
 * 与时间戳，供列表与详情直接展示。
 *
 * @param docId          文档 ID
 * @param title          文档标题
 * @param docType        文档类型
 * @param bizDomain      业务域
 * @param ownerDept      归属部门
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 * @param status         状态
 * @param statusReason   状态原因（解析失败原因等）
 * @param version        当前版本号
 * @param contentHash    正文指纹
 * @param chunkCount     生效分片数
 * @param createdAt      创建时间
 * @param updatedAt      更新时间
 */
public record AdminDocument(String docId,
                             String title,
                             String docType,
                             String bizDomain,
                             String ownerDept,
                             List<String> permissionTags,
                             List<String> aclGroups,
                             String status,
                             String statusReason,
                             long version,
                             String contentHash,
                             int chunkCount,
                             LocalDateTime createdAt,
                             LocalDateTime updatedAt) {

    public AdminDocument {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
