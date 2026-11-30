package com.holarag.web.ingest;

import java.util.List;

/**
 * 网页抓取入库指令。
 *
 * @param url            目标 URL
 * @param bizDomain      业务域
 * @param title          标题（可空；为空时用网页标题，再为空时用 URL）
 * @param ownerDept      归属部门（可空）
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 */
public record DocumentCrawlCommand(String url,
                                   String bizDomain,
                                   String title,
                                   String ownerDept,
                                   List<String> permissionTags,
                                   List<String> aclGroups) {

    public DocumentCrawlCommand {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
