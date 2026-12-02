package com.holarag.web.audit;

import java.util.Map;

/**
 * 管理操作审计记录（落库形态）。
 *
 * @param traceId   全链路 trace_id
 * @param userId    操作者（网关注入的最终用户）
 * @param tenantId  租户
 * @param bizDomain 业务域
 * @param docId     目标文档
 * @param operation 操作类型
 * @param outcome   结果
 * @param detail    补充信息
 */
public record AdminAuditRecord(String traceId,
                               String userId,
                               String tenantId,
                               String bizDomain,
                               String docId,
                               String operation,
                               String outcome,
                               Map<String, Object> detail) {
}
