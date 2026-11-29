package com.holarag.web.ingest;

import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * 上传请求参数。
 *
 * @param file           上传文件
 * @param bizDomain      目标业务域（须在调用方可见范围内）
 * @param ownerDept      归属部门（可选）
 * @param permissionTags 文档权限标签
 * @param aclGroups      文档授权组
 */
public record DocumentUploadCommand(MultipartFile file,
                                    String bizDomain,
                                    String ownerDept,
                                    List<String> permissionTags,
                                    List<String> aclGroups) {

    public DocumentUploadCommand {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
