package com.holarag.web.admin;

import com.holarag.core.admin.AdminDocument;
import com.holarag.core.admin.AdminDocumentPage;
import com.holarag.core.admin.AdminDocumentQuery;
import com.holarag.core.admin.AdminDocumentRepository;
import com.holarag.core.admin.AdminScopeChecker;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.web.audit.AdminAuditEvent;
import com.holarag.web.audit.AdminAuditRecord;
import com.holarag.web.audit.AdminAuditService;
import com.holarag.core.ingest.DocumentOperationConflictException;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.mq.tx.TxMessageProducer;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 知识库管理面编排集成测试（TDD 红阶段，任务 3.1 / 3.3 / 3.5）。
 *
 * <p>用真实仓储 + 真实 MySQL + 替身 Broker 网关：
 * 管理面的正确性落在<b>「权威源变更与事务消息同事务」</b>上，
 * 用内存替身会把最关键的那一段绕过去。
 *
 * <p>写操作的授权语义在这里一并验证：<b>缺少写授权时不得产生任何数据变更</b>。
 */
class DocumentAdminServiceIntegrationTest {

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
    private final RecordingBrokerGateway broker = new RecordingBrokerGateway();

    private String tenant;
    private DocumentAdminService service;
    /** 审计记录收集器。 */
    private final List<AdminAuditRecord> auditRecords = new ArrayList<>();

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
        tenant = "admin-svc-" + UUID.randomUUID().toString().substring(0, 8);
        GatewayIdentityResolver identityResolver = new GatewayIdentityResolver(
                new StubAclRepository(tenant, Set.of("hr")));
        AdminDocumentRepository adminRepository = new AdminDocumentRepository(jdbc);
        DocumentMetadataRepository metadataRepository = new DocumentMetadataRepository(jdbc);
        TxMessageProducer producer = new TxMessageProducer(broker, "test-topic", new ObjectMapper());
        service = new DocumentAdminService(identityResolver, adminRepository,
                metadataRepository, producer, new AdminScopeChecker(),
                new AdminAuditService(auditRecords::add));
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
        broker.messages.clear();
    }

    @Test
    @DisplayName("列表：只返回可见业务域的文档")
    void pageOnlyReturnsVisibleDocuments() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc("可见文档", "hr", "ACTIVE");
        insertDoc("不可见文档", "secret", "ACTIVE");

        AdminDocumentPage page = service.page(identity(Set.of()), query(null));

        assertThat(page.items()).extracting(AdminDocument::title).containsExactly("可见文档");
    }

    @Test
    @DisplayName("列表：按不可见业务域筛选时明确报参数非法")
    void pageRejectsInvisibleBizDomainFilter() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc("文档", "hr", "ACTIVE");

        assertThatThrownBy(() -> service.page(identity(Set.of()), query("secret")))
                .isInstanceOf(AdminBadRequestException.class);
    }

    @Test
    @DisplayName("详情：不可见文档按不存在处理")
    void detailTreatsInvisibleAsMissing() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("机密文档", "secret", "ACTIVE");

        assertThatThrownBy(() -> service.detail(identity(Set.of()), docId))
                .isInstanceOf(AdminDocumentNotFoundException.class);
    }

    @Test
    @DisplayName("详情：返回元数据与分片统计")
    void detailReturnsChunkCount() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");
        insertChunk(docId, "ACTIVE");

        AdminDocumentDetail detail = service.detail(identity(Set.of()), docId);

        assertThat(detail.document().title()).isEqualTo("员工手册");
        assertThat(detail.chunkCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("删除：缺少写授权时拒绝且不产生任何数据变更")
    void deleteWithoutWriteScopeChangesNothing() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");
        insertChunk(docId, "ACTIVE");

        assertThatThrownBy(() -> service.delete(identity(Set.of("kb:hr:read")), docId))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(statusOf(docId)).isEqualTo("ACTIVE");
        assertThat(activeChunkCount(docId)).isEqualTo(1);
        assertThat(broker.messages).isEmpty();
        assertThat(txLogCount(docId)).isZero();
    }

    @Test
    @DisplayName("删除：文档与分片同时失效且投递 DELETE 事务消息")
    void deleteSoftDeletesAndPublishesDeleteEvent() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");
        insertChunk(docId, "ACTIVE");

        AdminActionResult result = service.delete(identity(Set.of("kb:hr:write")), docId);

        assertThat(result.status()).isEqualTo("DELETED");
        assertThat(result.version()).isEqualTo(2L);
        assertThat(statusOf(docId)).isEqualTo("DELETED");
        assertThat(activeChunkCount(docId)).isZero();
        assertThat(txLogCount(docId)).isEqualTo(1);
        assertThat(broker.messages).hasSize(1);
        assertThat(broker.messages.get(0).operation()).isEqualTo("DELETE");
    }

    @Test
    @DisplayName("编辑：目标业务域不可见时拒绝且版本不变")
    void updateRejectsInvisibleTargetDomain() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");

        assertThatThrownBy(() -> service.update(identity(Set.of("kb:hr:write")), docId,
                new AdminDocumentUpdateCommand("新标题", "secret", null, List.of(), List.of())))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(versionOf(docId)).isEqualTo(1L);
        assertThat(titleOf(docId)).isEqualTo("员工手册");
        assertThat(broker.messages).isEmpty();
    }

    @Test
    @DisplayName("编辑：元数据更新、版本递增并投递 UPSERT 事务消息")
    void updateChangesMetadataAndPublishesUpsert() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");

        AdminActionResult result = service.update(identity(Set.of("kb:hr:write")), docId,
                new AdminDocumentUpdateCommand("新标题", "hr", "人事部",
                        List.of("tag-a"), List.of("group-a")));

        assertThat(result.version()).isEqualTo(2L);
        assertThat(titleOf(docId)).isEqualTo("新标题");
        assertThat(versionOf(docId)).isEqualTo(2L);
        assertThat(broker.messages).hasSize(1);
        assertThat(broker.messages.get(0).operation()).isEqualTo("UPSERT");
    }

    @Test
    @DisplayName("恢复：非已删除文档被拒绝")
    void restoreRejectsNonDeletedDocument() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");

        assertThatThrownBy(() -> service.restore(identity(Set.of("kb:hr:write")), docId))
                .isInstanceOf(DocumentOperationConflictException.class);

        assertThat(statusOf(docId)).isEqualTo("ACTIVE");
        assertThat(broker.messages).isEmpty();
    }

    @Test
    @DisplayName("恢复：已删除文档回到待处理并投递 UPSERT 事务消息")
    void restoreBringsDocumentBack() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "DELETED");

        AdminActionResult result = service.restore(identity(Set.of("kb:hr:write")), docId);

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.version()).isEqualTo(2L);
        assertThat(statusOf(docId)).isEqualTo("PENDING");
        assertThat(broker.messages).hasSize(1);
        assertThat(broker.messages.get(0).operation()).isEqualTo("UPSERT");
    }

    @Test
    @DisplayName("重建索引：版本递增并投递 UPSERT 事务消息")
    void reindexAdvancesVersion() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("员工手册", "hr", "ACTIVE");

        AdminActionResult result = service.reindex(identity(Set.of("kb:hr:write")), docId);

        assertThat(result.version()).isEqualTo(2L);
        assertThat(versionOf(docId)).isEqualTo(2L);
        assertThat(broker.messages).hasSize(1);
        assertThat(broker.messages.get(0).operation()).isEqualTo("UPSERT");
    }

    // ---------------- 管理操作审计 ----------------

    @Test
    @DisplayName("编辑文档留痕：操作者/文档/操作类型/结果")
    void editIsAudited() {
        String docId = insertDoc("原标题", "hr", "ACTIVE");

        service.update(identity(Set.of("kb:hr:write")), docId, new AdminDocumentUpdateCommand(
                "新标题", "hr", null, List.of("tag-a"), List.of("group-a")));

        assertThat(auditRecords).hasSize(1);
        AdminAuditRecord record = auditRecords.get(0);
        assertThat(record.userId()).isEqualTo("user-1");
        assertThat(record.docId()).isEqualTo(docId);
        assertThat(record.operation()).isEqualTo(AdminAuditEvent.OP_EDIT);
        assertThat(record.outcome()).isEqualTo(AdminAuditEvent.OUTCOME_OK);
        assertThat(record.bizDomain()).isEqualTo("hr");
    }

    @Test
    @DisplayName("软删留痕")
    void deleteIsAudited() {
        String docId = insertDoc("原标题", "hr", "ACTIVE");

        service.delete(identity(Set.of("kb:hr:write")), docId);

        assertThat(auditRecords).hasSize(1);
        assertThat(auditRecords.get(0).operation()).isEqualTo(AdminAuditEvent.OP_DELETE);
        assertThat(auditRecords.get(0).outcome()).isEqualTo(AdminAuditEvent.OUTCOME_OK);
    }

    @Test
    @DisplayName("恢复留痕")
    void restoreIsAudited() {
        String docId = insertDoc("原标题", "hr", "DELETED");

        service.restore(identity(Set.of("kb:hr:write")), docId);

        assertThat(auditRecords).hasSize(1);
        assertThat(auditRecords.get(0).operation()).isEqualTo(AdminAuditEvent.OP_RESTORE);
        assertThat(auditRecords.get(0).outcome()).isEqualTo(AdminAuditEvent.OUTCOME_OK);
    }

    @Test
    @DisplayName("重建索引留痕")
    void reindexIsAudited() {
        String docId = insertDoc("原标题", "hr", "ACTIVE");

        service.reindex(identity(Set.of("kb:hr:write")), docId);

        assertThat(auditRecords).hasSize(1);
        assertThat(auditRecords.get(0).operation()).isEqualTo(AdminAuditEvent.OP_REINDEX);
        assertThat(auditRecords.get(0).outcome()).isEqualTo(AdminAuditEvent.OUTCOME_OK);
    }

    @Test
    @DisplayName("缺写授权被拒也留痕，结果为 DENIED")
    void deniedOperationIsAudited() {
        String docId = insertDoc("原标题", "hr", "ACTIVE");

        assertThatThrownBy(() -> service.delete(identity(Set.of("kb:hr:read")), docId))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(auditRecords).hasSize(1);
        assertThat(auditRecords.get(0).operation()).isEqualTo(AdminAuditEvent.OP_DELETE);
        assertThat(auditRecords.get(0).outcome()).isEqualTo(AdminAuditEvent.OUTCOME_DENIED);
        assertThat(auditRecords.get(0).userId()).isEqualTo("user-1");
    }

    @Test
    @DisplayName("状态冲突被拒也留痕")
    void conflictedOperationIsAudited() {
        String docId = insertDoc("原标题", "hr", "ACTIVE");

        assertThatThrownBy(() -> service.restore(identity(Set.of("kb:hr:write")), docId))
                .isInstanceOf(DocumentOperationConflictException.class);

        assertThat(auditRecords).hasSize(1);
        assertThat(auditRecords.get(0).operation()).isEqualTo(AdminAuditEvent.OP_RESTORE);
        assertThat(auditRecords.get(0).outcome()).isEqualTo(AdminAuditEvent.OUTCOME_DENIED);
    }

    private GatewayIdentity identity(Set<String> scopes) {
        return new GatewayIdentity("user-1", scopes);
    }

    private AdminDocumentQuery query(String bizDomain) {
        return new AdminDocumentQuery(null, null, bizDomain, null, null, 0, 20);
    }

    private String statusOf(String docId) {
        return jdbc.queryForObject("SELECT status FROM doc_info WHERE doc_id = ?", String.class, docId);
    }

    private long versionOf(String docId) {
        Long version = jdbc.queryForObject(
                "SELECT version FROM doc_info WHERE doc_id = ?", Long.class, docId);
        return version == null ? -1L : version;
    }

    private String titleOf(String docId) {
        return jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?", String.class, docId);
    }

    private int activeChunkCount(String docId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ? AND status = 'ACTIVE'",
                Integer.class, docId);
        return count == null ? 0 : count;
    }

    private int txLogCount(String docId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM tx_log WHERE aggregate_id = ?", Integer.class, docId);
        return count == null ? 0 : count;
    }

    private String insertDoc(String title, String bizDomain, String status) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, title, biz_domain,"
                + " permission_tag, acl_group, status, content_hash, version)"
                + " VALUES (?, ?, ?, 'text', ?, ?, CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)",
                docId, tenant, "obj/" + docId, title, bizDomain,
                "[\"tag-a\"]", "[\"group-a\"]", status, "a".repeat(64));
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

    /**
     * 授权数据替身：用户固定属于一个组，该组覆盖给定业务域。
     */
    private static final class StubAclRepository implements AclRepository {

        private final String tenantId;
        private final Set<String> bizDomains;

        private StubAclRepository(String tenantId, Set<String> bizDomains) {
            this.tenantId = tenantId;
            this.bizDomains = bizDomains;
        }

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of(new UserGroupBinding("group-a", tenantId));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return bizDomains;
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of("tag-a");
        }
    }

    /**
     * Broker 网关替身：记录投递的事务消息，不触碰真实 Broker。
     *
     * <p><b>只记录已提交的消息</b>：半消息在提交前对消费者不可见，
     * 把半消息算成「已投递」会让「本地事务失败却发出了消息」这类问题被漏掉。
     */
    private static final class RecordingBrokerGateway implements TxBrokerGateway {

        private final List<TxMessagePayload> messages = new ArrayList<>();
        private final List<TxMessagePayload> pending = new ArrayList<>();
        private final ObjectMapper objectMapper = new ObjectMapper();

        @Override
        public Transaction beginTransaction() {
            return null;
        }

        @Override
        public void sendHalfMessage(Message message, Transaction transaction) {
            ByteBuffer body = message.getBody();
            byte[] bytes = new byte[body.remaining()];
            body.get(bytes);
            try {
                pending.add(objectMapper.readValue(
                        new String(bytes, StandardCharsets.UTF_8), TxMessagePayload.class));
            } catch (Exception e) {
                throw new IllegalStateException("消息解析失败", e);
            }
        }

        @Override
        public void commit(Transaction transaction) {
            messages.addAll(pending);
            pending.clear();
        }

        @Override
        public void rollback(Transaction transaction) {
            pending.clear();
        }
    }
}
