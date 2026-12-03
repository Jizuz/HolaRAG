package com.holarag.web.admin;

import java.util.List;

/**
 * 管理面可见范围上下文的响应体。
 *
 * @param tenantId       租户 ID
 * @param bizDomains     可见业务域
 * @param aclGroups      可见授权组
 * @param permissionTags 可见权限标签
 */
public record AdminAclContextResponse(String tenantId,
                                       List<String> bizDomains,
                                       List<String> aclGroups,
                                       List<String> permissionTags) {
}
