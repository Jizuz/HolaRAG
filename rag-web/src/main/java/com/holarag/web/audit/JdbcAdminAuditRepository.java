package com.holarag.web.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MySQL 的管理操作审计写入（{@code audit_admin_log}）。
 *
 * <p><b>只写操作行为，不写任何凭证明文</b>：表里没有令牌字段，也不落请求头原文。
 */
public class JdbcAdminAuditRepository implements AdminAuditRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcAdminAuditRepository.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public JdbcAdminAuditRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void save(AdminAuditRecord record) {
        jdbcTemplate.update("""
                INSERT INTO audit_admin_log (trace_id, user_id, tenant_id, biz_domain, doc_id,
                                            operation, outcome, detail)
                VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON))
                """,
                record.traceId(), record.userId(), record.tenantId(), record.bizDomain(),
                record.docId(), record.operation(), record.outcome(), toJson(record.detail()));
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            log.warn("[AdminAudit] 明细序列化失败，按空对象落库: {}", e.getMessage());
            return "{}";
        }
    }
}
