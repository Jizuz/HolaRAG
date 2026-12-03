package com.holarag.web.ingest;

import java.util.List;
import java.util.Set;

/**
 * 写入许可：可见范围与配额判定通过后的凭据。
 *
 * <p><b>许可携带已判定通过的业务域</b>：落库阶段直接用许可里的业务域，
 * 调用方无法在「判定通过」与「实际写入」之间换掉业务域——
 * 那类缝隙一旦出现就是越权写入。
 *
 * <p>同样地，许可还携带<b>调用方可见的授权组与权限标签</b>：
 * 落库阶段据此校验「指定授权组是否属于调用方」并为权限标签兜底。
 *
 * @param userId              最终用户
 * @param tenantId            租户（由服务端从身份与授权映射推导，不采信调用方指定）
 * @param bizDomain           已判定在可见范围内的业务域
 * @param visibleAclGroups    调用方可见的授权组
 * @param visiblePermissionTags 调用方可见的权限标签
 */
public record IngestPermit(String userId,
                           String tenantId,
                           String bizDomain,
                           Set<String> visibleAclGroups,
                           List<String> visiblePermissionTags) {

    /**
     * 兼容旧构造（无可见授权组与标签）。
     */
    public IngestPermit(String userId, String tenantId, String bizDomain) {
        this(userId, tenantId, bizDomain, Set.of(), List.of());
    }
}
