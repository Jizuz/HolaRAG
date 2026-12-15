package com.holarag.core.chunk;

import com.fasterxml.jackson.core.type.TypeReference;
import com.holarag.core.sql.InClause;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MySQL 的分片回表实现。
 *
 * <p><b>批量单次查询</b>：按 {@code IN} 取回，避免逐条查询造成的 N+1。
 */
public class JdbcChunkRepository implements ChunkRepository {

    private static final Logger log = LoggerFactory.getLogger(JdbcChunkRepository.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();
    /** 查询超时（秒）。JDBC 的超时粒度是秒，无法表达 150ms 这类预算。 */
    private final int queryTimeoutSeconds;

    public JdbcChunkRepository(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, DEFAULT_QUERY_TIMEOUT_SECONDS);
    }

    public JdbcChunkRepository(JdbcTemplate jdbcTemplate, int queryTimeoutSeconds) {
        this.jdbcTemplate = jdbcTemplate;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
        this.jdbcTemplate.setQueryTimeout(queryTimeoutSeconds);
    }

    /** 回表查询超时（秒）。 */
    public static final int DEFAULT_QUERY_TIMEOUT_SECONDS = 1;

    @Override
    @CircuitBreaker(name = "mysql")
    public List<ChunkRecord> findByIds(List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return List.of();
        }
        // 占位符按数量显式生成：JdbcTemplate 不会把 IN (?) 改写成多个占位符（见 InClause）
        List<ChunkRecord> records = jdbcTemplate.query("""
                SELECT c.chunk_id, c.doc_id, c.chunk_text, c.heading_path, c.biz_domain,
                       c.permission_tag, c.acl_group, c.version, c.tenant_id, c.status,
                       d.version AS doc_version
                FROM doc_chunk c
                JOIN doc_info d ON d.doc_id = c.doc_id
                WHERE c.chunk_id IN """ + InClause.placeholders(chunkIds.size()),
                (rs, rowNum) -> new ChunkRecord(
                        rs.getString("chunk_id"),
                        rs.getString("doc_id"),
                        rs.getString("chunk_text"),
                        rs.getString("heading_path"),
                        rs.getString("biz_domain"),
                        parseTags(rs.getString("permission_tag")),
                        parseTags(rs.getString("acl_group")),
                        rs.getLong("version"),
                        rs.getString("tenant_id"),
                        rs.getString("status"),
                        rs.getLong("doc_version")),
                chunkIds.toArray());
        if (records.size() != chunkIds.size()) {
            log.debug("[ChunkRepository] 回表命中 {} / {} 个分片", records.size(), chunkIds.size());
        }
        return records;
    }

    @Override
    public void markVectorIndexed(String chunkId) {
        jdbcTemplate.update(
                "UPDATE doc_chunk SET vector_indexed = 1 WHERE chunk_id = ?", chunkId);
    }

    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[ChunkRepository] 权限字段解析失败，按空处理");
            return new ArrayList<>();
        }
    }
}
