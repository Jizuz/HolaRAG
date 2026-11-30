package com.holarag.web.admin;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 文档详情响应。
 *
 * @param docId          文档 ID
 * @param title          标题
 * @param docType        文档类型
 * @param bizDomain      业务域
 * @param ownerDept      归属部门
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 * @param status         状态
 * @param statusReason   状态原因
 * @param version        版本号
 * @param contentHash    正文指纹
 * @param chunkCount     生效分片数
 * @param createdAt      创建时间
 * @param updatedAt      更新时间
 */
public record DocumentDetailResponse(String docId,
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
}
