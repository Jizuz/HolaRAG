package com.holarag.core.ingest;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分片生命周期维护：版本失效与内容级去重判定。
 */
public class ChunkLifecycleRepository implements ChunkStatusRepository {

    private static final Logger log = LoggerFactory.getLogger(ChunkLifecycleRepository.class);

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public ChunkLifecycleRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 失效同文档下版本号更小的分片。
     *
     * <p><b>先改权威源、再删索引</b>：顺序反了会留下「状态 ACTIVE 但索引已删」的空洞，
     * 表现为<b>搜不到</b>而不是报错，定位成本极高。
     *
     * @param docId         文档 ID
     * @param currentVersion 当前版本号
     * @return 被失效的分片 ID
     */
    public List<String> invalidateOlderVersions(String docId, long currentVersion) {
        List<String> invalidated = jdbcTemplate.queryForList("""
                SELECT chunk_id FROM doc_chunk
                WHERE doc_id = ? AND version < ? AND status = 'ACTIVE'
                """,
                String.class, docId, currentVersion);
        if (invalidated.isEmpty()) {
            return invalidated;
        }
        jdbcTemplate.update("""
                UPDATE doc_chunk SET status = 'DELETED'
                WHERE doc_id = ? AND version < ? AND status = 'ACTIVE'
                """, docId, currentVersion);
        log.info("[ChunkLifecycle] 旧版本分片已失效 docId={} currentVersion={} invalidated={}",
                docId, currentVersion, invalidated.size());
        return invalidated;
    }

    /**
     * 查询某文档某版本的分片。
     */
    public List<ChunkRow> findChunks(String docId, long version) {
        return jdbcTemplate.query("""
                SELECT chunk_id, chunk_text, tenant_id, biz_domain, permission_tag, acl_group
                FROM doc_chunk WHERE doc_id = ? AND version = ? AND status = 'ACTIVE'
                """,
                (rs, rowNum) -> new ChunkRow(
                        rs.getString("chunk_id"),
                        rs.getString("chunk_text"),
                        rs.getString("tenant_id"),
                        rs.getString("biz_domain"),
                        parseTags(rs.getString("permission_tag")),
                        parseTags(rs.getString("acl_group"))),
                docId, version);
    }

    /**
     * 查询某文档的全部分片标识（不分状态）。
     *
     * <p>用于<b>整文档删除</b>：文档被软删时其分片已全部失效，
     * 此时索引侧的清理必须覆盖这些分片——只查生效分片会漏掉它们。
     *
 * @param docId 文档 ID
     * @return 分片标识列表
     */
    public List<String> findChunkIds(String docId) {
        return jdbcTemplate.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ?", String.class, docId);
    }

    /**
     * 判断分片在权威源中是否生效。
     *
     * @param chunkId 分片 ID
     * @return true 表示生效
     */
    @Override
    public boolean isActive(String chunkId) {
        if (chunkId == null || chunkId.isBlank()) {
            return false;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE chunk_id = ? AND status = 'ACTIVE'",
                Integer.class, chunkId);
        return count != null && count > 0;
    }

    /**
     * 内容级去重判定：同租户下是否已存在正文指纹相同的生效文档。
     *
     * <p><b>只认 {@code status='ACTIVE'} 的文档</b>：待解析文档的内容指纹是占位值
     * （全 0），若不限定状态，占位值会被误判成「内容重复」。
     *
     * @param tenantId      租户
     * @param contentHash   正文指纹
     * @param excludeDocId  排除的文档 ID（自身）
     */
    public boolean existsActiveDocumentByContentHash(String tenantId,
                                                     String contentHash,
                                                     String excludeDocId) {
        Integer count = jdbcTemplate.queryForObject("""
                SELECT COUNT(1) FROM doc_info
                WHERE tenant_id = ? AND content_hash = ? AND status = 'ACTIVE' AND doc_id <> ?
                """,
                Integer.class, tenantId, contentHash,
                excludeDocId == null ? "" : excludeDocId);
        return count != null && count > 0;
    }

    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[ChunkLifecycle] 权限字段解析失败，按空处理");
            return new ArrayList<>();
        }
    }

    /**
     * 分片行。
     *
     * @param chunkId        分片 ID
     * @param content        分片正文
     * @param tenantId       租户
     * @param bizDomain      业务域
     * @param permissionTags 权限标签
     * @param aclGroups      授权组
     */
    public record ChunkRow(String chunkId,
                           String content,
                           String tenantId,
                           String bizDomain,
                           List<String> permissionTags,
                           List<String> aclGroups) {
    }
}
