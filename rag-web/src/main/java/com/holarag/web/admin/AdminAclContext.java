package com.holarag.web.admin;

import java.util.List;

/**
 * 管理面可见范围上下文。
 *
 * <p>回答「调用方能在哪些业务域里操作、能用哪些授权组」——
 * 前端据此渲染下拉，避免自带与引擎不一致的硬编码词表。
 *
 * @param tenantId       租户 ID（来自授权映射，不采信调用方指定）
 * @param bizDomains     可见业务域
 * @param aclGroups      可见授权组
 * @param permissionTags 可见权限标签
 */
public record AdminAclContext(String tenantId,
                              List<String> bizDomains,
                              List<String> aclGroups,
                              List<String> permissionTags) {
}
