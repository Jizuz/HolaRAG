package com.holarag.core.admin;

import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.ingest.DocumentOperationConflictException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 知识库管理面写侧集成测试（TDD 红阶段，任务 1.4 / 1.5）。
 *
 * <p>三条硬规则：
 * <ol>
 *   <li><b>文档与分片同事务</b>——「文档已删但分片仍生效」等于删不掉
 *       （回表按 {@code doc_chunk.status='ACTIVE'} 过滤）；</li>
 *   <li><b>与 tx_log 同事务</b>——事务日志是 Broker 回查的唯一依据，
 *       缺了它消息会被反复回查直至丢弃；</li>
 *   <li><b>版本乐观校验</b>——并发管理操作不得互相覆盖。</li>
 * </ol>
 */
class AdminDocumentWriteIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final List<String> createdDocIds = new ArrayList<>();
    private String tenant;
    private DocumentMetadataRepository repository;

    @BeforeAll
    static void setUpDatabase() {
        try {
            DriverManagerDataSource dataSource = new DriverManagerDataSource(URL, USER, PASSWORD);
            jdbc = new JdbcTemplate(dataSource);
            jdbc.queryForObject("SELECT 1", Integer.class);
            available = true;
        } catch (RuntimeException e) {
            available = false;
        }
    }

    @BeforeEach
    void setUp() {
        tenant = "admin-write-" + UUID.randomUUID().toString().substring(0, 8);
        repository = new DocumentMetadataRepository(jdbc);
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM tx_log WHERE aggregate_id = ?", docId);
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("软删：文档置为已删除且版本递增")
    void softDeleteMarksDocumentDeleted() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        repository.softDeleteDocument(txId(), docId, tenant, 1L);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, version FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("DELETED");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("软删：该文档全部分片置为已删除")
    void softDeleteInvalidatesAllChunks() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");
        insertChunk(docId, "ACTIVE");
        insertChunk(docId, "ACTIVE");

        repository.softDeleteDocument(txId(), docId, tenant, 1L);

        assertThat(activeChunkCount(docId)).isZero();
    }

    @Test
    @DisplayName("软删：不波及其它文档的分片")
    void softDeleteDoesNotTouchOtherDocuments() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");
        String otherDocId = insertDoc("ACTIVE");
        insertChunk(docId, "ACTIVE");
        insertChunk(otherDocId, "ACTIVE");

        repository.softDeleteDocument(txId(), docId, tenant, 1L);

        assertThat(activeChunkCount(otherDocId)).isEqualTo(1);
    }

    @Test
    @DisplayName("软删：写 DELETE 事务日志")
    void softDeleteWritesDeleteTxLog() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");
        String txId = txId();

        repository.softDeleteDocument(txId, docId, tenant, 1L);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT operation, status, version FROM tx_log WHERE tx_id = ?", txId);
        assertThat(row.get("operation")).isEqualTo("DELETE");
        assertThat(row.get("status")).isEqualTo("COMMITTED");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("软删：事务日志写失败时文档状态不变")
    void softDeleteRollsBackWhenTxLogWriteFails() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");
        insertChunk(docId, "ACTIVE");
        // 复用已存在的 tx_id → tx_log 主键冲突 → 整个事务必须回滚
        String conflictingTxId = txId();
        jdbc.update("INSERT INTO tx_log (tx_id, aggregate_type, aggregate_id, tenant_id, version,"
                + " operation, status, payload)"
                + " VALUES (?, 'DOC', ?, ?, 1, 'UPSERT', 'COMMITTED', CAST(? AS JSON))",
                conflictingTxId, docId, tenant, "{\"docId\":\"" + docId + "\"}");

        assertThatThrownBy(() -> repository.softDeleteDocument(conflictingTxId, docId, tenant, 1L))
                .isInstanceOf(RuntimeException.class);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(activeChunkCount(docId)).isEqualTo(1);
    }

    @Test
    @DisplayName("软删：版本被并发改动时拒绝")
    void softDeleteRejectsStaleVersion() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        assertThatThrownBy(() -> repository.softDeleteDocument(txId(), docId, tenant, 99L))
                .isInstanceOf(DocumentOperationConflictException.class);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("恢复：状态回到待处理且版本递增")
    void restoreResetsStatusAndIncrementsVersion() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("DELETED");

        repository.restoreDocument(txId(), docId, tenant, 1L);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, version FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("恢复：非已删除文档被拒绝")
    void restoreRejectsNonDeletedDocument() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        assertThatThrownBy(() -> repository.restoreDocument(txId(), docId, tenant, 1L))
                .isInstanceOf(DocumentOperationConflictException.class);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, version FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(1L);
    }

    @Test
    @DisplayName("重建索引：版本递增并回到待处理")
    void reindexIncrementsVersion() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        repository.reindexDocument(txId(), docId, tenant, 1L);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, version FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("PENDING");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("编辑：元数据更新且版本递增")
    void updateMetadataUpdatesFields() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        repository.updateDocumentMetadata(txId(), docId, tenant, 1L,
                "新标题", "finance", "财务部", List.of("tag-x"), List.of("group-x"));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT title, biz_domain, owner_dept, permission_tag, acl_group, version"
                        + " FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("title")).isEqualTo("新标题");
        assertThat(row.get("biz_domain")).isEqualTo("finance");
        assertThat(row.get("owner_dept")).isEqualTo("财务部");
        assertThat(row.get("permission_tag")).asString().contains("tag-x");
        assertThat(row.get("acl_group")).asString().contains("group-x");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
    }

    @Test
    @DisplayName("编辑：版本被并发改动时拒绝")
    void updateMetadataRejectsStaleVersion() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        assertThatThrownBy(() -> repository.updateDocumentMetadata(txId(), docId, tenant, 99L,
                "新标题", "hr", null, List.of(), List.of()))
                .isInstanceOf(DocumentOperationConflictException.class);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT title FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("title")).isEqualTo("原标题");
    }

    @Test
    @DisplayName("编辑：该文档的生效分片被立即失效——权限变更即时生效")
    void updateMetadataInvalidatesActiveChunks() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");
        insertChunk(docId, "ACTIVE");

        repository.updateDocumentMetadata(txId(), docId, tenant, 1L,
                "新标题", "hr", null, List.of("tag-x"), List.of("group-x"));

        // 旧分片仍带着旧权限：不在同一事务内失效的话，重新入库的窗口里旧权限仍然生效
        assertThat(activeChunkCount(docId)).isZero();
    }

    @Test
    @DisplayName("编辑：状态回到待处理")
    void updateMetadataResetsStatus() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("ACTIVE");

        repository.updateDocumentMetadata(txId(), docId, tenant, 1L,
                "新标题", "hr", null, List.of("tag-x"), List.of("group-x"));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status FROM doc_info WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("PENDING");
    }

    private int activeChunkCount(String docId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ? AND status = 'ACTIVE'",
                Integer.class, docId);
        return count == null ? 0 : count;
    }

    private String txId() {
        return UUID.randomUUID().toString();
    }

    private String insertDoc(String status) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, title, biz_domain,"
                + " permission_tag, acl_group, status, content_hash, version)"
                + " VALUES (?, ?, ?, 'text', '原标题', 'hr',"
                + " CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)",
                docId, tenant, "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]",
                status, "f".repeat(64));
        return docId;
    }

    private void insertChunk(String docId, String status) {
        jdbc.update("INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, chunk_strategy,"
                + " tenant_id, biz_domain, permission_tag, acl_group, content_hash, status, version)"
                + " VALUES (?, ?, '正文', 'text', 'recursive-character', ?, 'hr',"
                + " CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)",
                UUID.randomUUID().toString(), docId, tenant, "[\"tag-a\"]", "[\"group-a\"]",
                UUID.randomUUID().toString().replace("-", "") + "0".repeat(32), status);
    }
}
