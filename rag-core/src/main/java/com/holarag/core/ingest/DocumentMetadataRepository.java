package com.holarag.core.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档主表与事务日志的写入。
 *
 * <p><b>关键约束</b>：{@code doc_info} 与 {@code tx_log} 必须在<b>同一事务</b>内写入。
 * 分两次提交会产生「文档已入库但事务日志缺失」——Broker 回查时按消息 key 查不到
 * 记录，只能返回 UNKNOWN，消息被反复回查直至丢弃（README §2.5.1）。
 */
public class DocumentMetadataRepository {

    private static final Logger log = LoggerFactory.getLogger(DocumentMetadataRepository.class);

    /** 文档尚未解析时的内容指纹占位值（全 0）。 */
    public static final String CONTENT_HASH_PENDING = "0".repeat(64);

    /** 事务日志的聚合类型。 */
    private static final String AGGREGATE_TYPE_DOC = "DOC";

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public DocumentMetadataRepository(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new DataSourceTransactionManager(jdbcTemplate.getDataSource()));
    }

    public DocumentMetadataRepository(JdbcTemplate jdbcTemplate,
                                      PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    /**
     * 写入待处理文档与事务日志（同一事务）。
     *
     * @param txId           事务 ID（必须与消息 key 一致，否则回查无从判定）
     * @param docId          文档 ID
     * @param tenantId       租户
     * @param objectKey      对象存储键
     * @param docType        文档类型
     * @param bizDomain      业务域
     * @param ownerDept      归属部门
     * @param permissionTags 权限标签
     * @param aclGroups      授权组
     * @param version        版本号
     */
    public void insertPendingDocument(String txId,
                                      String docId,
                                      String tenantId,
                                      String objectKey,
                                      String docType,
                                      String bizDomain,
                                      String ownerDept,
                                      List<String> permissionTags,
                                      List<String> aclGroups,
                                      long version) {
        String payload = toJson(new TxPayload(docId, tenantId, version));
        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update("""
                    INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                          owner_dept, permission_tag, acl_group, status,
                                          content_hash, version)
                    VALUES (?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), 'PENDING', ?, ?)
                    """,
                    docId, tenantId, objectKey, docType, bizDomain, ownerDept,
                    toJson(permissionTags), toJson(aclGroups), CONTENT_HASH_PENDING, version);
            jdbcTemplate.update("""
                    INSERT INTO tx_log (tx_id, aggregate_type, aggregate_id, tenant_id, version,
                                        operation, status, payload)
                    VALUES (?, ?, ?, ?, ?, 'UPSERT', 'COMMITTED', CAST(? AS JSON))
                    """,
                    txId, AGGREGATE_TYPE_DOC, docId, tenantId, version, payload);
        });
        log.info("[MetadataRepository] 待处理文档已入库 docId={} tenant={} version={}", docId, tenantId, version);
    }

    /**
     * 查询文档元信息。
     */
    public Optional<DocumentMetadata> findByDocId(String docId) {
        List<DocumentMetadata> rows = jdbcTemplate.query("""
                SELECT doc_id, status, status_reason, version, content_hash, biz_domain, tenant_id
                FROM doc_info WHERE doc_id = ?
                """,
                (rs, rowNum) -> new DocumentMetadata(
                        rs.getString("doc_id"),
                        rs.getString("status"),
                        rs.getString("status_reason"),
                        rs.getLong("version"),
                        rs.getString("content_hash"),
                        rs.getString("biz_domain"),
                        rs.getString("tenant_id")),
                docId);
        return rows.stream().findFirst();
    }

    /**
     * 查询入库所需的文档记录。
     */
    public Optional<IngestRecord> findForIngest(String docId) {
        List<IngestRecord> rows = jdbcTemplate.query("""
                SELECT doc_id, tenant_id, object_key, doc_type, biz_domain, owner_dept,
                       permission_tag, acl_group, status, version
                FROM doc_info WHERE doc_id = ?
                """,
                (rs, rowNum) -> new IngestRecord(
                        rs.getString("doc_id"),
                        rs.getString("tenant_id"),
                        rs.getString("object_key"),
                        rs.getString("doc_type"),
                        rs.getString("biz_domain"),
                        rs.getString("owner_dept"),
                        parseTags(rs.getString("permission_tag")),
                        parseTags(rs.getString("acl_group")),
                        rs.getString("status"),
                        rs.getLong("version")),
                docId);
        return rows.stream().findFirst();
    }

    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[MetadataRepository] 权限字段解析失败，按空处理");
            return new ArrayList<>();
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("JSON 序列化失败", e);
        }
    }

    /**
     * 入库所需的文档记录。
     *
     * @param docId          文档 ID
     * @param tenantId       租户
     * @param objectKey      对象存储键
     * @param docType        文档类型
     * @param bizDomain      业务域
     * @param ownerDept      归属部门
     * @param permissionTags 权限标签
     * @param aclGroups      授权组
     * @param status         当前状态
     * @param version        当前版本号
     */
    public record IngestRecord(String docId,
                               String tenantId,
                               String objectKey,
                               String docType,
                               String bizDomain,
                               String ownerDept,
                               List<String> permissionTags,
                               List<String> aclGroups,
                               String status,
                               long version) {
    }

    /**
     * 事务日志载荷。
     */
    public record TxPayload(String docId, String tenantId, long version) {
    }

    /**
     * 文档元信息。
     */
    public record DocumentMetadata(String docId,
                                   String status,
                                   String statusReason,
                                   long version,
                                   String contentHash,
                                   String bizDomain,
                                   String tenantId) {
    }
}
