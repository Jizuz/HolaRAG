package com.holarag.web.audit;

import java.util.Map;

/**
 * 管理操作审计事件（待落库的原始信息）。
 *
 * @param tenantId  租户
 * @param bizDomain 业务域（被拒时可能为空）
 * @param docId     目标文档
 * @param operation 操作类型：EDIT / DELETE / RESTORE / REINDEX
 * @param outcome   结果：OK / DENIED / FAILED
 * @param detail    补充信息（拒绝原因、版本等）
 */
public record AdminAuditEvent(String tenantId,
                              String bizDomain,
                              String docId,
                              String operation,
                              String outcome,
                              Map<String, Object> detail) {

    public AdminAuditEvent {
        detail = detail == null ? Map.of() : Map.copyOf(detail);
    }

    /** 操作成功。 */
    public static final String OUTCOME_OK = "OK";

    /** 被拒绝（越权 / 状态冲突）。 */
    public static final String OUTCOME_DENIED = "DENIED";

    /** 执行失败（内部错误）。 */
    public static final String OUTCOME_FAILED = "FAILED";

    /** 编辑元数据。 */
    public static final String OP_EDIT = "EDIT";

    /** 软删。 */
    public static final String OP_DELETE = "DELETE";

    /** 恢复。 */
    public static final String OP_RESTORE = "RESTORE";

    /** 重建索引。 */
    public static final String OP_REINDEX = "REINDEX";
}
