package com.holarag.web.ingest;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * PENDING 补偿扫描集成测试（TDD 红阶段，任务 1.1）。
 *
 * <p>打真实 MySQL：扫描条件依赖 {@code doc_info(status, updated_at)} 索引，
 * 判定依赖 {@code tx_log(aggregate_id, version, operation)}。
 */
class PendingCompensationScannerIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    /** 滞留阈值：测试里用 10 分钟，文档超过 30 分钟即算滞留。 */
    private static final Duration THRESHOLD = Duration.ofMinutes(10);

    private final List<String> createdDocIds = new ArrayList<>();
    private RecordingMessageSender sender;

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
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        sender = new RecordingMessageSender();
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
    @DisplayName("滞留超阈值的 PENDING 文档被重新投递")
    void stalePendingDocumentIsRepublished() {
        String docId = insertPendingDoc(Instant.now().minus(Duration.ofMinutes(30)));
        insertTxLog(docId, 1L, "COMMITTED", "{\"docId\":\"" + docId + "\",\"version\":1}");

        CompensationReport report = scanner().scan();

        assertThat(report.scanned()).isPositive();
        assertThat(sender.sent).anyMatch(message ->
                message.tag().equals("UPSERT") && message.body().contains(docId));
        // 重新投递的事件必须与原事件一致（doc_id + version），否则消费端无法幂等。
        // 注意 MySQL 的 JSON 列会重新序列化（冒号后带空格），故用正则而非字面量比对
        assertThat(sender.sent).anyMatch(message ->
                message.body().contains(docId)
                        && message.body().matches(".*\"version\"\s*:\s*1.*"));
    }

    @Test
    @DisplayName("未超过阈值的 PENDING 文档不被投递——正常排队不算异常")
    void freshPendingDocumentIsNotRepublished() {
        String docId = insertPendingDoc(Instant.now());
        insertTxLog(docId, 1L, "COMMITTED", "{\"docId\":\"" + docId + "\",\"version\":1}");

        CompensationReport report = scanner().scan();

        // 断言按文档：库里可能存在其它滞留文档，不应被本用例牵连
        assertThat(sender.sent).noneMatch(message -> message.body().contains(docId));
    }

    @Test
    @DisplayName("无已提交事务记录的 PENDING 文档不投递，且计入人工介入")
    void pendingWithoutCommittedTxIsEscalated() {
        String docId = insertPendingDoc(Instant.now().minus(Duration.ofMinutes(30)));
        // 不写 tx_log：事务未提交，文档不该处于 PENDING

        CompensationReport report = scanner().scan();

        assertThat(report.manualIntervention()).isPositive();
        assertThat(report.alertedDocIds()).contains(docId);
        assertThat(sender.sent).noneMatch(message -> message.body().contains(docId));
    }

    @Test
    @DisplayName("事务未提交（ROLLBACK）的文档同样计入人工介入")
    void rolledBackTxIsEscalated() {
        String docId = insertPendingDoc(Instant.now().minus(Duration.ofMinutes(30)));
        insertTxLog(docId, 1L, "ROLLBACK", "{\"docId\":\"" + docId + "\",\"version\":1}");

        CompensationReport report = scanner().scan();

        assertThat(report.manualIntervention()).isPositive();
        assertThat(sender.sent).noneMatch(message -> message.body().contains(docId));
    }

    private PendingCompensationScanner scanner() {
        return new PendingCompensationScanner(jdbc, sender, "hola_rag_doc_change", THRESHOLD, 100);
    }

    private String insertPendingDoc(Instant updatedAt) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version, updated_at)
                VALUES (?, 'tenant-1', ?, 'text', 'hr', CAST(? AS JSON), CAST(? AS JSON),
                        'PENDING', ?, 1, ?)
                """,
                docId, "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]", "0".repeat(64),
                Timestamp.from(updatedAt));
        return docId;
    }

    private void insertTxLog(String docId, long version, String status, String payload) {
        jdbc.update("""
                INSERT INTO tx_log (tx_id, aggregate_type, aggregate_id, tenant_id, version,
                                    operation, status, payload)
                VALUES (?, 'DOC', ?, 'tenant-1', ?, 'UPSERT', ?, CAST(? AS JSON))
                """,
                UUID.randomUUID().toString(), docId, version, status, payload);
    }

    /**
     * 记录投递内容的发送器替身。
     */
    static final class RecordingMessageSender implements com.holarag.mq.producer.MessageSender {

        private final List<Message> sent = new ArrayList<>();

        @Override
        public void send(String topic, String tag, String body) {
            sent.add(new Message(topic, tag, body));
        }
    }

    /**
     * 已发送的消息。
     */
    record Message(String topic, String tag, String body) {
    }
}
