package com.holarag.web.audit;

/**
 * 管理操作审计写入。
 */
@FunctionalInterface
public interface AdminAuditRepository {

    /**
     * 写入一条审计记录。
     *
     * @param record 审计记录
     */
    void save(AdminAuditRecord record);
}
