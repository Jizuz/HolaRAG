package com.holarag.core.admin;

import java.util.Set;

/**
 * 管理面列表查询条件。
 *
 * <p><b>{@code visibleBizDomains} 是收窄条件，不是过滤条件</b>：它由服务端从身份
 * 与授权映射推导，调用方不得传入；为空时结果必为空集。
 *
 * @param tenantId          租户 ID
 * @param visibleBizDomains 调用方可见的业务域
 * @param bizDomain         业务域精确筛选（可空）
 * @param status            状态筛选（可空；为空时排除已删除文档）
 * @param keyword           标题关键字（可空）
 * @param offset            分页偏移
 * @param limit             分页条数上限
 */
public record AdminDocumentQuery(String tenantId,
                                 Set<String> visibleBizDomains,
                                 String bizDomain,
                                 String status,
                                 String keyword,
                                 int offset,
                                 int limit) {

    public AdminDocumentQuery {
        visibleBizDomains = visibleBizDomains == null ? Set.of() : Set.copyOf(visibleBizDomains);
    }
}
