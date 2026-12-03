package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessageProducer;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 共享写入闸门集成测试（TDD 红阶段，任务 1.1 / 1.3）。
 *
 * <p>闸门是三条写入口（上传 / 抓取 / 粘贴）共用的唯一入口，必须保证：
 * <ul>
 *   <li><b>许可阶段</b>完成可见范围判定与配额获取，且配额只消耗一次；</li>
 *   <li><b>落库阶段</b>文档与事务日志同事务、对象存储落盘，失败不留孤儿对象。</li>
 * </ul>
 */
class DocumentIngestWriterTest {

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
    /** 各表在本次用例开始前的行数（库中可能已有其它数据，只断言增量）。 */
    private int docInfoBaseline;
    private int txLogBaseline;
    private Path objectRoot;
    private RecordingBrokerGateway broker;
    private DocumentIngestWriter writer;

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
    void setUp() throws IOException {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        docInfoBaseline = docInfoCount();
        txLogBaseline = txLogCount();
        objectRoot = Files.createTempDirectory("hola-writer-test");
        broker = new RecordingBrokerGateway();
        DocumentObjectStore objectStore = new LocalFileDocumentObjectStore(objectRoot);
        writer = new DocumentIngestWriter(
                new GatewayIdentityResolver(new StubAclRepository()),
                new StubAclRepository(),
                objectStore,
                new DocumentMetadataRepository(jdbc),
                new TxMessageProducer(broker, "hola_rag_doc_change",
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                null);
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
    @DisplayName("许可阶段：业务域越权即拒绝，且不写任何数据")
    void permitRejectsInvisibleBizDomain() {
        assertThatThrownBy(() -> writer.permit(identity(), "secret", List.of("group-a")))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("许可阶段：缺少身份即拒绝")
    void permitRejectsMissingIdentity() {
        assertThatThrownBy(() -> writer.permit(null, "hr", List.of()))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("许可阶段：指定他人授权组即拒绝，且不写任何数据")
    void permitRejectsForeignAclGroup() {
        assertThatThrownBy(() -> writer.permit(identity(), "hr", List.of("group-foreign")))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("授权组");

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("落库阶段：未指定权限标签时按授权组的标签写入（否则分片对所有人不可见）")
    void storeDerivesPermissionTagsFromAclGroup() throws IOException {
        IngestPermit permit = writer.permit(identity(), "hr", List.of("group-a"));

        DocumentUploadResult result = writer.store(permit,
                new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)),
                6, "manual.md", "markdown", null, "dept-1",
                List.of(), List.of("group-a"));
        createdDocIds.add(result.docId());

        String tags = jdbc.queryForObject(
                "SELECT permission_tag FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        assertThat(tags).contains("tag-a");
    }

    @Test
    @DisplayName("落库阶段：文档与事务日志同事务落库，对象存储落盘")
    void storePersistsMetadataTxLogAndObject() throws IOException {
        IngestPermit permit = writer.permit(identity(), "hr", List.of("group-a"));

        DocumentUploadResult result = writer.store(permit,
                new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)),
                6, "manual.md", "markdown", "手工标题", "dept-1",
                List.of("tag-a"), List.of("group-a"));
        createdDocIds.add(result.docId());

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.version()).isEqualTo(1L);

        String status = jdbc.queryForObject("SELECT status FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(status).isEqualTo("PENDING");

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("手工标题");

        // 事务日志与文档同事务：有文档必有 tx_log
        Integer txLogs = jdbc.queryForObject(
                "SELECT COUNT(1) FROM tx_log WHERE aggregate_id = ?", Integer.class, result.docId());
        assertThat(txLogs).isEqualTo(1);

        String objectKey = jdbc.queryForObject(
                "SELECT object_key FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        assertThat(objectRoot.resolve(objectKey)).exists();
    }

    @Test
    @DisplayName("落库阶段：写入的业务域取自许可，不接受调用方另传")
    void storeUsesBizDomainFromPermit() {
        IngestPermit permit = writer.permit(identity(), "hr", List.of("group-a"));

        DocumentUploadResult result = writer.store(permit,
                new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)),
                6, "manual.md", "markdown", null, "dept-1",
                List.of("tag-a"), List.of("group-a"));
        createdDocIds.add(result.docId());

        String bizDomain = jdbc.queryForObject(
                "SELECT biz_domain FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        assertThat(bizDomain).isEqualTo("hr");
    }

    @Test
    @DisplayName("落库阶段：标题为空时按文件名推导")
    void storeDerivesTitleWhenAbsent() {
        IngestPermit permit = writer.permit(identity(), "hr", List.of("group-a"));

        DocumentUploadResult result = writer.store(permit,
                new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)),
                6, "员工手册.md", "markdown", null, "dept-1",
                List.of("tag-a"), List.of("group-a"));
        createdDocIds.add(result.docId());

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("员工手册");
    }

    @Test
    @DisplayName("落库阶段：权威源写入失败时已存对象被清理，不留孤儿文件")
    void storeCleansUpObjectWhenPersistenceFails() throws IOException {
        DocumentIngestWriter failing = new DocumentIngestWriter(
                new GatewayIdentityResolver(new StubAclRepository()),
                new StubAclRepository(),
                new LocalFileDocumentObjectStore(objectRoot),
                new DocumentMetadataRepository(jdbc) {
                    @Override
                    public void insertPendingDocument(String txId, String docId, String tenantId,
                                                      String objectKey, String docType, String title,
                                                      String bizDomain, String ownerDept,
                                                      List<String> permissionTags,
                                                      List<String> aclGroups, long version) {
                        throw new IllegalStateException("模拟落库失败");
                    }
                },
                new TxMessageProducer(broker, "hola_rag_doc_change",
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                null);
        IngestPermit permit = failing.permit(identity(), "hr", List.of("group-a"));

        assertThatThrownBy(() -> failing.store(permit,
                new ByteArrayInputStream("正文".getBytes(StandardCharsets.UTF_8)),
                6, "manual.md", "markdown", null, "dept-1",
                List.of("tag-a"), List.of("group-a")))
                .isInstanceOf(IllegalStateException.class);

        try (var files = Files.walk(objectRoot)) {
            assertThat(files.filter(Files::isRegularFile).count()).isZero();
        }
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    private int docInfoCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM doc_info", Integer.class);
        return count == null ? 0 : count;
    }

    private int txLogCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM tx_log", Integer.class);
        return count == null ? 0 : count;
    }

    /** 授权数据替身：用户固定属于一个覆盖 hr 域的组。 */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of(new UserGroupBinding("group-a", "tenant-1"));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return Set.of("hr");
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of("tag-a");
        }
    }

    /** Broker 网关替身：记录消息 key。 */
    static final class RecordingBrokerGateway implements TxBrokerGateway {

        private List<String> lastKeys = List.of();

        @Override
        public Transaction beginTransaction() {
            return null;
        }

        @Override
        public void sendHalfMessage(Message message, Transaction transaction) {
            if (message.getKeys() != null) {
                lastKeys = List.copyOf(message.getKeys());
            }
        }

        @Override
        public void commit(Transaction transaction) {
        }

        @Override
        public void rollback(Transaction transaction) {
        }
    }
}
