package com.holarag.web.ingest;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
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

import java.io.IOException;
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
 * 粘贴文本入库服务集成测试（TDD 红阶段，任务 3.1）。
 *
 * <p>三条硬规则：标题必填、正文非空、正文有大小上限；任一不满足都不得产生数据。
 */
class DocumentTextIngestServiceTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    /** 粘贴正文大小上限（测试用小值）。 */
    private static final long MAX_TEXT_BYTES = 1024;

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final List<String> createdDocIds = new ArrayList<>();
    private int docInfoBaseline;
    private int txLogBaseline;
    private Path objectRoot;
    private DocumentTextIngestService service;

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
        objectRoot = Files.createTempDirectory("hola-text-test");
        service = new DocumentTextIngestService(writer(), MAX_TEXT_BYTES);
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
    @DisplayName("粘贴文本成功入库，正文以 Markdown 落对象存储")
    void textIsStoredAsMarkdown() throws IOException {
        DocumentUploadResult result = service.ingest(identity(),
                new DocumentTextCommand("会议纪要", "# 纪要\n正文内容", "hr", "dept-1",
                        List.of("tag-a"), List.of("group-a")));
        createdDocIds.add(result.docId());

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(docInfoCount()).isEqualTo(docInfoBaseline + 1);

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("会议纪要");

        String docType = jdbc.queryForObject("SELECT doc_type FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(docType).isEqualTo("markdown");

        String objectKey = jdbc.queryForObject(
                "SELECT object_key FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        Path object = objectRoot.resolve(objectKey);
        assertThat(object).exists();
        assertThat(Files.readString(object)).contains("正文内容");
    }

    @Test
    @DisplayName("正文为空被拒绝，且不产生任何数据")
    void blankContentRejected() {
        assertThatThrownBy(() -> service.ingest(identity(),
                new DocumentTextCommand("纪要", "   \n  ", "hr", null, List.of(), List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("标题为空被拒绝，且不产生任何数据")
    void blankTitleRejected() {
        assertThatThrownBy(() -> service.ingest(identity(),
                new DocumentTextCommand("  ", "正文", "hr", null, List.of(), List.of())))
                .isInstanceOf(IllegalArgumentException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
    }

    @Test
    @DisplayName("正文超限被拒绝，且不产生任何数据")
    void oversizedContentRejected() {
        String huge = "x".repeat((int) MAX_TEXT_BYTES + 1);

        assertThatThrownBy(() -> service.ingest(identity(),
                new DocumentTextCommand("纪要", huge, "hr", null, List.of(), List.of())))
                .isInstanceOf(UploadRejectedException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
    }

    @Test
    @DisplayName("业务域越权被拒绝，且不产生任何数据")
    void invisibleBizDomainRejected() {
        assertThatThrownBy(() -> service.ingest(identity(),
                new DocumentTextCommand("纪要", "正文", "secret", null, List.of(), List.of())))
                .isInstanceOf(AccessDeniedException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
    }

    private DocumentIngestWriter writer() {
        return new DocumentIngestWriter(
                new GatewayIdentityResolver(new StubAclRepository()),
                new StubAclRepository(),
                new LocalFileDocumentObjectStore(objectRoot),
                new DocumentMetadataRepository(jdbc),
                new TxMessageProducer(new NoopBrokerGateway(), "hola_rag_doc_change",
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                null);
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

    /** Broker 网关替身。 */
    static final class NoopBrokerGateway implements TxBrokerGateway {

        @Override
        public Transaction beginTransaction() {
            return null;
        }

        @Override
        public void sendHalfMessage(Message message, Transaction transaction) {
        }

        @Override
        public void commit(Transaction transaction) {
        }

        @Override
        public void rollback(Transaction transaction) {
        }
    }
}
