package com.holarag.web.audit;

/**
 * 检索审计写入。
 */
public interface AuditRepository {

    /**
     * 写入一条检索审计记录。
     */
    void save(AuditRecord record);
}
