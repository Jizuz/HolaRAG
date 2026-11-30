package com.holarag.core.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.common.DocumentOperation;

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
     * @param title          文档标题（管理面展示与标题检索用）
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
                                      String title,
                                      String bizDomain,
                                      String ownerDept,
                                      List<String> permissionTags,
                                      List<String> aclGroups,
                                      long version) {
        String payload = toJson(new TxPayload(docId, tenantId, version));
        transactionTemplate.executeWithoutResult(status -> {
            jdbcTemplate.update("""
                    INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, title, biz_domain,
                                          owner_dept, permission_tag, acl_group, status,
                                          content_hash, version)
                    VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), 'PENDING', ?, ?)
                    """,
                    docId, tenantId, objectKey, docType, title, bizDomain, ownerDept,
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

    /**
     * 软删文档：置为已删除、失效全部分片、写事务日志（同一事务）。
     *
     * <p><b>分片失效必须与文档状态同事务</b>：回表按 {@code doc_chunk.status='ACTIVE'}
     * 过滤，只改文档不改分片等于没删。
     *
     * <p><b>版本乐观校验</b>：{@code expectedVersion} 与权威源不符时拒绝，
     * 避免两个并发管理操作互相覆盖。
     *
     * @param txId           事务 ID（须与消息 key 一致）
     * @param docId          文档 ID
     * @param tenantId       租户 ID
     * @param expectedVersion 期望的当前版本号
     */
    public void softDeleteDocument(String txId,
                                   String docId,
                                   String tenantId,
                                   long expectedVersion) {
        long newVersion = expectedVersion + 1;
        transactionTemplate.executeWithoutResult(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE doc_info SET status = 'DELETED', status_reason = NULL, version = ?
                    WHERE doc_id = ? AND tenant_id = ? AND version = ?
                    """,
                    newVersion, docId, tenantId, expectedVersion);
            expectUpdated(updated, docId, expectedVersion);

            // 分片失效：只动生效分片（历史版本分片本就是失效态）
            jdbcTemplate.update("""
                    UPDATE doc_chunk SET status = 'DELETED'
                    WHERE doc_id = ? AND status = 'ACTIVE'
                    """, docId);

            insertTxLog(txId, docId, tenantId, newVersion, DocumentOperation.DELETE);
        });
        log.info("[MetadataRepository] 文档已软删 docId={} tenant={} version={}", docId, tenantId, newVersion);
    }

    /**
     * 恢复文档：状态回到待处理、版本递增、写事务日志（同一事务）。
     *
     * <p>分片不在此处恢复——恢复靠重新入库重新产出分片，
     * 直接把旧分片改回生效会让索引与正文脱节。
     *
     * @param txId            事务 ID
     * @param docId           文档 ID
     * @param tenantId        租户 ID
     * @param expectedVersion 期望的当前版本号
     */
    public void restoreDocument(String txId,
                                String docId,
                                String tenantId,
                                long expectedVersion) {
        long newVersion = expectedVersion + 1;
        transactionTemplate.executeWithoutResult(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE doc_info SET status = 'PENDING', status_reason = NULL, version = ?
                    WHERE doc_id = ? AND tenant_id = ? AND version = ? AND status = 'DELETED'
                    """,
                    newVersion, docId, tenantId, expectedVersion);
            expectUpdated(updated, docId, expectedVersion);

            insertTxLog(txId, docId, tenantId, newVersion, DocumentOperation.UPSERT);
        });
        log.info("[MetadataRepository] 文档已恢复 docId={} tenant={} version={}", docId, tenantId, newVersion);
    }

    /**
     * 重建索引：状态回到待处理、版本递增、写事务日志（同一事务）。
     *
     * <p>不直接操作索引：索引是派生数据，重建走「重新入库 → 重新产出分片 → 重新投递
     * 索引事件」，与内容变更走同一条通路。
     *
     * @param txId            事务 ID
     * @param docId           文档 ID
     * @param tenantId        租户 ID
     * @param expectedVersion 期望的当前版本号
     */
    public void reindexDocument(String txId,
                                String docId,
                                String tenantId,
                                long expectedVersion) {
        long newVersion = expectedVersion + 1;
        transactionTemplate.executeWithoutResult(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE doc_info SET status = 'PENDING', status_reason = NULL, version = ?
                    WHERE doc_id = ? AND tenant_id = ? AND version = ?
                    """,
                    newVersion, docId, tenantId, expectedVersion);
            expectUpdated(updated, docId, expectedVersion);

            insertTxLog(txId, docId, tenantId, newVersion, DocumentOperation.UPSERT);
        });
        log.info("[MetadataRepository] 文档重建索引已受理 docId={} version={}", docId, newVersion);
    }

    /**
     * 编辑文档元数据：更新字段、版本递增、写事务日志（同一事务）。
     *
     * <p>版本递增是必要的：分片上冗余了业务域与权限字段，
     * 元数据变更要靠重新入库落到分片上，而重新入库以版本区分。
     *
     * @param txId            事务 ID
     * @param docId           文档 ID
     * @param tenantId        租户 ID
     * @param expectedVersion 期望的当前版本号
     * @param title           新标题
     * @param bizDomain       新业务域
     * @param ownerDept       新归属部门
     * @param permissionTags  新权限标签
     * @param aclGroups       新授权组
     */
    public void updateDocumentMetadata(String txId,
                                       String docId,
                                       String tenantId,
                                       long expectedVersion,
                                       String title,
                                       String bizDomain,
                                       String ownerDept,
                                       List<String> permissionTags,
                                       List<String> aclGroups) {
        long newVersion = expectedVersion + 1;
        transactionTemplate.executeWithoutResult(status -> {
            int updated = jdbcTemplate.update("""
                    UPDATE doc_info SET title = ?, biz_domain = ?, owner_dept = ?,
                                        permission_tag = CAST(? AS JSON),
                                        acl_group = CAST(? AS JSON),
                                        status = 'PENDING', status_reason = NULL,
                                        version = ?
                    WHERE doc_id = ? AND tenant_id = ? AND version = ?
                    """,
                    title, bizDomain, ownerDept,
                    toJson(permissionTags), toJson(aclGroups), newVersion,
                    docId, tenantId, expectedVersion);
            expectUpdated(updated, docId, expectedVersion);

            // 生效分片立即失效：权限字段变更必须在同一事务内生效，
            // 否则「重新入库」的窗口里旧权限仍在生效——收窄权限却仍可见，是比报错更糟的结果
            jdbcTemplate.update("""
                    UPDATE doc_chunk SET status = 'DELETED'
                    WHERE doc_id = ? AND status = 'ACTIVE'
                    """, docId);

            insertTxLog(txId, docId, tenantId, newVersion, DocumentOperation.UPSERT);
        });
        log.info("[MetadataRepository] 文档元数据已更新 docId={} version={}", docId, newVersion);
    }

    /**
     * 写事务日志（回查依据）。
     *
     * <p>与业务写在同一事务内：缺了它，Broker 回查查不到记录只能返回未定，
     * 消息会被反复回查直至丢弃（README §2.5.1）。
     */
    private void insertTxLog(String txId,
                             String docId,
                             String tenantId,
                             long version,
                             String operation) {
        String payload = toJson(new TxPayload(docId, tenantId, version));
        jdbcTemplate.update("""
                INSERT INTO tx_log (tx_id, aggregate_type, aggregate_id, tenant_id, version,
                                    operation, status, payload)
                VALUES (?, ?, ?, ?, ?, ?, 'COMMITTED', CAST(? AS JSON))
                """,
                txId, AGGREGATE_TYPE_DOC, docId, tenantId, version, operation, payload);
    }

    /**
     * 版本/状态校验失败时抛出冲突。
     *
     * <p>更新影响行数为 0 只有两种可能：文档不存在或不属于该租户，
     * 或版本/状态与调用方读到的不一致（并发改动）。两者都不该被静默忽略。
     */
    private void expectUpdated(int updated, String docId, long expectedVersion) {
        if (updated == 0) {
            throw new DocumentOperationConflictException(
                    "文档状态或版本已变化，操作被拒绝 docId=" + docId
                            + " expectedVersion=" + expectedVersion);
        }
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
     * @param title          文档标题（管理面展示与标题检索用）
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
