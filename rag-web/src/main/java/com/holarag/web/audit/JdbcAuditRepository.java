package com.holarag.web.audit;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MySQL 的检索审计写入（{@code audit_query_log}）。
 *
 * <p><b>只写检索行为，不写任何凭证明文</b>：表里没有令牌字段，也不落请求头原文。
 */
public class JdbcAuditRepository implements AuditRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcAuditRepository.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public JdbcAuditRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void save(AuditRecord record) {
        jdbcTemplate.update("""
                INSERT INTO audit_query_log (trace_id, app_id, user_id, tenant_id, query_text, query_hash,
                                            vector_candidates, keyword_candidates, after_filter_count,
                                            filtered_chunk_ids, returned_chunk_ids, returned_count,
                                            degraded, mode, latency_ms, vector_source)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), ?, ?, ?, ?, ?)
                """,
                record.traceId(), record.appId(), record.userId(), record.tenantId(),
                record.queryText(), record.queryHash(),
                record.vectorCandidates(), record.keywordCandidates(), record.afterFilterCount(),
                toJson(record.filteredChunkIds()), toJson(record.returnedChunkIds()),
                record.returnedCount(), record.degraded(), record.mode(), record.latencyMs(),
                record.vectorSource());
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("审计明细序列化失败", e);
        }
    }
}
