package com.holarag.web.admin;

import java.util.List;

/**
 * 文档元数据编辑指令。
 *
 * <p><b>null 表示不修改该字段</b>；权限标签与授权组传空集合表示清空
 * （清空授权组会让分片无法参与权限过滤，因此被拒绝）。
 *
 * @param title          新标题
 * @param bizDomain      新业务域
 * @param ownerDept      新归属部门
 * @param permissionTags 新权限标签
 * @param aclGroups      新授权组
 */
public record AdminDocumentUpdateCommand(String title,
                                         String bizDomain,
                                         String ownerDept,
                                         List<String> permissionTags,
                                         List<String> aclGroups) {

    public AdminDocumentUpdateCommand {
        permissionTags = permissionTags == null ? null : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? null : List.copyOf(aclGroups);
    }
}
