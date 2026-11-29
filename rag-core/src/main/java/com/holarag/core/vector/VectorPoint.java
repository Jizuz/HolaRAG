package com.holarag.core.vector;

import java.util.List;

/**
 * 分片向量写入载荷。
 *
 * @param chunkId        分片标识（同时作为向量库的点 ID）
 * @param docId          所属文档 ID
 * @param version        所属版本号
 * @param vector         向量
 * @param tenantId       租户
 * @param bizDomain      业务域
 * @param permissionTags 权限标签
 * @param aclGroups      授权组
 */
public record VectorPoint(String chunkId,
                          String docId,
                          long version,
                          float[] vector,
                          String tenantId,
                          String bizDomain,
                          List<String> permissionTags,
                          List<String> aclGroups) {

    public VectorPoint {
        permissionTags = permissionTags == null ? List.of() : List.copyOf(permissionTags);
        aclGroups = aclGroups == null ? List.of() : List.copyOf(aclGroups);
    }
}
