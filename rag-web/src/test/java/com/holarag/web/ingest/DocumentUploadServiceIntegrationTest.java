package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
import com.holarag.core.parsing.UploadGuard;
import com.holarag.core.parsing.UploadRejectedException;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 上传服务集成测试（TDD 红阶段，任务 2.2）。
 *
 * <p>打真实 MySQL，验证最关键的一条：<b>{@code doc_info} 与 {@code tx_log} 同生共死</b>，
 * 且 {@code tx_log.tx_id} 与消息 key 一致——不一致的话，Broker 回查永远查不到记录，
 * 消息会被反复回查直至丢弃（README §2.5.1）。
 */
class DocumentUploadServiceIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    /** 上传大小上限：1MB（测试用小值）。 */
    private static final long MAX_UPLOAD_BYTES = 1024 * 1024;

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final List<String> createdDocIds = new ArrayList<>();
    /** 各表在本次用例开始前的行数（库中可能已有其它数据，只断言增量）。 */
    private int docInfoBaseline;
    private int txLogBaseline;
    private Path objectRoot;
    private RecordingBrokerGateway broker;
    private DocumentUploadService service;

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
        objectRoot = Files.createTempDirectory("hola-upload-test");
        broker = new RecordingBrokerGateway();
        DocumentObjectStore objectStore = new LocalFileDocumentObjectStore(objectRoot);
        service = new DocumentUploadService(
                new UploadGuard(MAX_UPLOAD_BYTES,
                        List.of("pdf", "markdown", "text", "csv", "word", "excel", "html")),
                writer(objectStore, new DocumentMetadataRepository(jdbc)));
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM tx_log WHERE aggregate_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("上传成功：doc_info 与 tx_log 同事务落库，且 tx_id 与消息 key 一致")
    void successfulUploadWritesMetadataAndTxLogAtomically() {
        DocumentUploadResult result = service.upload(identity(), command("doc.md", "# 标题\n正文".getBytes(
                StandardCharsets.UTF_8), "hr"));
        createdDocIds.add(result.docId());

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(result.version()).isEqualTo(1L);

        String status = jdbc.queryForObject("SELECT status FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(status).isEqualTo("PENDING");

        // tx_log 与消息 key 的 tx_id 必须一致，否则回查查不到记录
        String txId = jdbc.queryForObject(
                "SELECT tx_id FROM tx_log WHERE aggregate_id = ?", String.class, result.docId());
        assertThat(txId).isNotBlank();
        assertThat(broker.lastKeys).containsExactly(txId);
        String txStatus = jdbc.queryForObject(
                "SELECT status FROM tx_log WHERE aggregate_id = ?", String.class, result.docId());
        assertThat(txStatus).isEqualTo("COMMITTED");
    }

    @Test
    @DisplayName("上传成功：原始文件已落对象存储，权威源记录对象键")
    void successfulUploadStoresOriginalFile() {
        DocumentUploadResult result = service.upload(identity(), command("doc.md",
                "# 标题\n正文".getBytes(StandardCharsets.UTF_8), "hr"));
        createdDocIds.add(result.docId());

        String objectKey = jdbc.queryForObject(
                "SELECT object_key FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        assertThat(objectKey).contains(result.docId());
        assertThat(objectRoot.resolve(objectKey)).exists();
    }

    @Test
    @DisplayName("上传成功：doc_info.title 取文件名去扩展名")
    void successfulUploadDerivesTitleFromFileName() {
        DocumentUploadResult result = service.upload(identity(), command("员工手册.md",
                "# 标题\n正文".getBytes(StandardCharsets.UTF_8), "hr"));
        createdDocIds.add(result.docId());

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("员工手册");
    }

    @Test
    @DisplayName("文件超限被拒绝，且不产生文档与事务日志")
    void oversizedUploadLeavesNoData() {
        byte[] tooLarge = new byte[(int) MAX_UPLOAD_BYTES + 1];
        java.util.Arrays.fill(tooLarge, (byte) 'a');

        assertThatThrownBy(() -> service.upload(identity(), command("big.txt", tooLarge, "hr")))
                .isInstanceOf(UploadRejectedException.class)
                .satisfies(e -> assertThat(((UploadRejectedException) e).kind())
                        .isEqualTo(UploadRejectedException.Kind.TOO_LARGE));

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("扩展名伪装被拒绝，且不产生文档与事务日志")
    void spoofedUploadLeavesNoData() {
        assertThatThrownBy(() -> service.upload(identity(),
                command("fake.pdf", "这其实是纯文本，不是 PDF".getBytes(StandardCharsets.UTF_8), "hr")))
                .isInstanceOf(UploadRejectedException.class)
                .satisfies(e -> assertThat(((UploadRejectedException) e).kind())
                        .isEqualTo(UploadRejectedException.Kind.SPOOFED));

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("业务域超出可见范围被拒绝，且不产生文档与事务日志")
    void forbiddenBizDomainLeavesNoData() {
        assertThatThrownBy(() -> service.upload(identity(),
                command("doc.md", "# 标题".getBytes(StandardCharsets.UTF_8), "secret")))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("落库失败时已存对象被清理，不留孤儿文件")
    void failedPersistenceRemovesOrphanObject() {
        // 用一个必然落库失败的仓储触发清理路径
        DocumentUploadService failing = new DocumentUploadService(
                new UploadGuard(MAX_UPLOAD_BYTES,
                        List.of("pdf", "markdown", "text", "csv", "word", "excel", "html")),
                writer(new LocalFileDocumentObjectStore(objectRoot),
                        new DocumentMetadataRepository(jdbc) {
                            @Override
                            public void insertPendingDocument(String txId, String docId, String tenantId,
                                                              String objectKey, String docType, String title,
                                                              String bizDomain, String ownerDept,
                                                              List<String> permissionTags,
                                                              List<String> aclGroups, long version) {
                                throw new IllegalStateException("模拟落库失败");
                            }
                        }));

        assertThatThrownBy(() -> failing.upload(identity(),
                command("doc.md", "# 标题".getBytes(StandardCharsets.UTF_8), "hr")))
                .isInstanceOf(IllegalStateException.class);

        try (var files = Files.walk(objectRoot)) {
            assertThat(files.filter(Files::isRegularFile).count()).isZero();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------- 夹具 ----------

    private DocumentIngestWriter writer(DocumentObjectStore objectStore,
                                        DocumentMetadataRepository metadataRepository) {
        return new DocumentIngestWriter(
                new GatewayIdentityResolver(new StubAclRepository()),
                new StubAclRepository(),
                objectStore,
                metadataRepository,
                new TxMessageProducer(broker, "hola_rag_doc_change",
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                null);
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    private DocumentUploadCommand command(String fileName, byte[] content, String bizDomain) {
        MultipartFile file = new MockMultipartFile("file", fileName,
                "application/octet-stream", content);
        return new DocumentUploadCommand(file, bizDomain, "dept-1",
                List.of("tag-a"), List.of("group-hr"));
    }

    private Integer docInfoCount() {
        return jdbc.queryForObject("SELECT COUNT(1) FROM doc_info", Integer.class);
    }

    private Integer txLogCount() {
        return jdbc.queryForObject("SELECT COUNT(1) FROM tx_log", Integer.class);
    }

    /**
     * 记录消息 key 的 Broker 网关替身。
     */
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

    /**
     * 授权仓储替身：user-1 属于 tenant-1 的 hr 域组。
     */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            if (!"user-1".equals(userId)) {
                return List.of();
            }
            return List.of(new UserGroupBinding("group-hr", "tenant-1"));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return new LinkedHashSet<>(List.of("hr"));
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return new LinkedHashSet<>(List.of("tag-a"));
        }
    }
}
