package com.holarag.core.chunk;

import java.util.List;

/**
 * 分片记录（MySQL 回表结果）。
 *
 * <p><b>回表是检索的最后一道闸门</b>：向量索引与 ES 都是可重建的派生索引，
 * 其中可能残留已失效分片或旧版本正文；最终返回的内容必须取自这里。
 *
 * @param chunkId        分片 ID
 * @param docId          文档 ID
 * @param content        分片正文
 * @param headingPath    章节路径
 * @param bizDomain      业务域
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 * @param version        分片所属版本号
 * @param tenantId       租户
 * @param status         分片状态（ACTIVE / DELETED）
 * @param docVersion     文档当前版本号（用于识别落后版本的分片）
 */
public record ChunkRecord(String chunkId,
                          String docId,
                          String content,
                          String headingPath,
                          String bizDomain,
                          List<String> permissionTags,
                          List<String> aclGroups,
                          long version,
                          String tenantId,
                          String status,
                          long docVersion) {

    public ChunkRecord {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
