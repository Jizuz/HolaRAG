package com.holarag.web.ingest;

import java.util.List;

/**
 * 分片索引事件（写入侧）。
 *
 * @param chunkId        分片 ID
 * @param docId          所属文档 ID
 * @param version        所属版本号
 * @param content        分片正文
 * @param tenantId       租户
 * @param bizDomain      业务域
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 */
public record ChunkIndexEvent(String chunkId,
                               String docId,
                               long version,
                               String content,
                               String tenantId,
                               String bizDomain,
                               List<String> permissionTags,
                               List<String> aclGroups) {

    public ChunkIndexEvent {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
