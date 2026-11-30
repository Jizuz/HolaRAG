package com.holarag.web.ingest;

import java.util.List;

/**
 * 粘贴文本入库指令。
 *
 * @param title          标题（必填）
 * @param content        正文（必填，不得为空白）
 * @param bizDomain      业务域
 * @param ownerDept      归属部门（可空）
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 */
public record DocumentTextCommand(String title,
                                  String content,
                                  String bizDomain,
                                  String ownerDept,
                                  List<String> permissionTags,
                                  List<String> aclGroups) {

    public DocumentTextCommand {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
