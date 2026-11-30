package com.holarag.core.admin;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 知识库管理面的读取（列表、详情、分片统计）。
 *
 * <p><b>范围收窄发生在 SQL 里</b>：租户与可见业务域是 WHERE 条件而非内存过滤。
 * 先把全租户文档拉出来再丢弃，既浪费连接与内存，也让「不可见」变成一个
 * 只在应用层生效的约定——一旦有人另写一条查询绕过它，就会泄露。
 *
 * <p>写侧（编辑 / 软删 / 恢复）不在本类：它们必须与 {@code tx_log} 同事务，
 * 由 {@code DocumentMetadataRepository} 承担。
 */
public class AdminDocumentRepository {

    private static final Logger log = LoggerFactory.getLogger(AdminDocumentRepository.class);

    private static final String SELECT_COLUMNS = """
            SELECT doc_id, title, doc_type, biz_domain, owner_dept, permission_tag, acl_group,
                   status, status_reason, version, content_hash,
                   (SELECT COUNT(1) FROM doc_chunk c
                     WHERE c.doc_id = doc_info.doc_id AND c.status = 'ACTIVE') AS chunk_count,
                   created_at, updated_at
            FROM doc_info
            """;

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AdminDocumentRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 分页查询文档。
     *
     * @param query 查询条件
     * @return 一页文档与命中总数
     */
    public AdminDocumentPage findPage(AdminDocumentQuery query) {
        if (query.visibleBizDomains().isEmpty() || query.tenantId() == null) {
            // 可见范围为空 = 恒不命中任何内容（不降级为全库）
            return new AdminDocumentPage(0, List.of());
        }
        List<Object> args = new ArrayList<>();
        String where = buildWhere(query, args);

        Long total = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM doc_info" + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(query.limit());
        pageArgs.add(query.offset());
        List<AdminDocument> items = jdbcTemplate.query(
                SELECT_COLUMNS + where + " ORDER BY updated_at DESC, doc_id DESC LIMIT ? OFFSET ?",
                (rs, rowNum) -> mapDocument(rs),
                pageArgs.toArray());

        log.debug("[AdminRepository] 列表查询 tenant={} domains={} total={}",
                query.tenantId(), query.visibleBizDomains(), total);
        return new AdminDocumentPage(total == null ? 0L : total, items);
    }

    /**
     * 查询单个文档详情。
     *
     * @param docId             文档 ID
     * @param tenantId          租户 ID
     * @param visibleBizDomains 调用方可见业务域
     * @return 详情；不可见或不存在时为空
     */
    public Optional<AdminDocument> findByDocId(String docId,
                                                String tenantId,
                                                Set<String> visibleBizDomains) {
        if (visibleBizDomains.isEmpty() || tenantId == null) {
            return Optional.empty();
        }
        List<Object> args = new ArrayList<>();
        args.add(docId);
        args.add(tenantId);
        String placeholders = placeholders(visibleBizDomains.size());
        args.addAll(visibleBizDomains);

        List<AdminDocument> rows = jdbcTemplate.query(
                SELECT_COLUMNS + " WHERE doc_id = ? AND tenant_id = ? AND biz_domain IN ("
                        + placeholders + ")",
                (rs, rowNum) -> mapDocument(rs),
                args.toArray());
        return rows.stream().findFirst();
    }


    /**
     * 构造 WHERE 子句与对应参数。
     */
    private String buildWhere(AdminDocumentQuery query, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE tenant_id = ? AND biz_domain IN (");
        where.append(placeholders(query.visibleBizDomains().size())).append(')');
        args.add(query.tenantId());
        args.addAll(query.visibleBizDomains());

        if (query.bizDomain() != null && !query.bizDomain().isBlank()) {
            where.append(" AND biz_domain = ?");
            args.add(query.bizDomain().trim());
        }
        if (query.status() != null && !query.status().isBlank()) {
            where.append(" AND status = ?");
            args.add(query.status().trim());
        } else {
            // 默认排除已删除文档：软删是回收站语义，需要显式按状态筛才可见
            where.append(" AND status <> 'DELETED'");
        }
        if (query.keyword() != null && !query.keyword().isBlank()) {
            where.append(" AND title LIKE ?");
            args.add("%" + escapeLike(query.keyword().trim()) + "%");
        }
        return where.toString();
    }

    private static String placeholders(int size) {
        return String.join(",", java.util.Collections.nCopies(size, "?"));
    }

    /**
     * 转义 LIKE 通配符：关键字里的 {@code %} 与 {@code _} 必须按字面匹配，
     否则用户搜「100%」会变成「匹配任意内容」。
     */
    private static String escapeLike(String keyword) {
        return keyword.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }

    private AdminDocument mapDocument(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new AdminDocument(
                rs.getString("doc_id"),
                rs.getString("title"),
                rs.getString("doc_type"),
                rs.getString("biz_domain"),
                rs.getString("owner_dept"),
                parseTags(rs.getString("permission_tag")),
                parseTags(rs.getString("acl_group")),
                rs.getString("status"),
                rs.getString("status_reason"),
                rs.getLong("version"),
                rs.getString("content_hash"),
                rs.getInt("chunk_count"),
                toLocalDateTime(rs.getTimestamp("created_at")),
                toLocalDateTime(rs.getTimestamp("updated_at")));
    }

    private static LocalDateTime toLocalDateTime(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toLocalDateTime();
    }

    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[AdminRepository] 权限字段解析失败，按空处理");
            return List.of();
        }
    }
}
