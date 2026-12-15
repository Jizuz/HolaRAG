package com.holarag.core.chunk;

import com.fasterxml.jackson.core.type.TypeReference;
import com.holarag.core.sql.InClause;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 权威源分片读取（MySQL {@code doc_chunk} + {@code doc_info}）。
 *
 * <p>只取**生效**分片：分片自身 {@code status='ACTIVE'} 且文档也未删除。
 */
public class JdbcChunkIndexSource implements ChunkIndexSource {

    private static final Logger log = LoggerFactory.getLogger(JdbcChunkIndexSource.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public JdbcChunkIndexSource(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<IndexableChunk> loadActiveChunks() {
        List<IndexableChunk> chunks = jdbcTemplate.query("""
                SELECT c.chunk_id, c.doc_id, c.chunk_text, c.biz_domain,
                       c.permission_tag, c.acl_group, c.version, c.tenant_id
                FROM doc_chunk c
                JOIN doc_info d ON d.doc_id = c.doc_id
                WHERE c.status = 'ACTIVE' AND d.status = 'ACTIVE'
                """,
                (rs, rowNum) -> new IndexableChunk(
                        rs.getString("chunk_id"),
                        rs.getString("doc_id"),
                        rs.getLong("version"),
                        rs.getString("chunk_text"),
                        rs.getString("tenant_id"),
                        rs.getString("biz_domain"),
                        parseTags(rs.getString("permission_tag")),
                        parseTags(rs.getString("acl_group"))));
        log.info("[ChunkIndexSource] 读取生效分片 count={}", chunks.size());
        return chunks;
    }

    @Override
    public List<IndexableChunk> loadChunksByIds(java.util.Collection<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return List.of();
        }
        // 占位符按数量显式生成：JdbcTemplate 不会把 IN (?) 改写成多个占位符（见 InClause）
        List<IndexableChunk> chunks = jdbcTemplate.query("""
                SELECT c.chunk_id, c.doc_id, c.chunk_text, c.biz_domain,
                       c.permission_tag, c.acl_group, c.version, c.tenant_id
                FROM doc_chunk c
                JOIN doc_info d ON d.doc_id = c.doc_id
                WHERE c.status = 'ACTIVE' AND d.status = 'ACTIVE'
                  AND c.chunk_id IN """ + InClause.placeholders(chunkIds.size()),
                (rs, rowNum) -> new IndexableChunk(
                        rs.getString("chunk_id"),
                        rs.getString("doc_id"),
                        rs.getLong("version"),
                        rs.getString("chunk_text"),
                        rs.getString("tenant_id"),
                        rs.getString("biz_domain"),
                        parseTags(rs.getString("permission_tag")),
                        parseTags(rs.getString("acl_group"))),
                chunkIds.toArray());
        log.info("[ChunkIndexSource] 按标识读取生效分片 count={}", chunks.size());
        return chunks;
    }

    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[ChunkIndexSource] 权限字段解析失败，按空处理");
            return List.of();
        }
    }
}
