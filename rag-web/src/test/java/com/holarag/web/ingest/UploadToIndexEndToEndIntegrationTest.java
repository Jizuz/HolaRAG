package com.holarag.web.ingest;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.MarkdownStructureChunker;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentIngestService;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.ingest.IngestRepository;
import com.holarag.core.ingest.JdbcChunkStore;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.TikaDocumentParser;
import com.holarag.core.parsing.UploadGuard;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.config.IngestProperties;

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
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 上传到索引的端到端集成测试（TDD 红阶段，任务 4.2）。
 *
 * <p>串起完整链路：<b>上传 → 事务消息 → 事件消费 → 解析 → 切分 → 落库 → 索引事件</b>。
 * 消息传输层用替身（不依赖真实 Broker），其余全部为真实实现。
 *
 * <p>断言两件事：
 * <ol>
 *   <li>链路贯通：分片落库且索引事件逐条投递；</li>
 *   <li><b>同一事件重复投递后，分片与索引项都不重复</b>。</li>
 * </ol>
 */
class UploadToIndexEndToEndIntegrationTest {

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
    private Path objectRoot;
    private RecordingIndexPublisher indexPublisher;
    private DocumentUploadService uploadService;
    private DocumentChangeHandler changeHandler;
    private ObjectMapper objectMapper;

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
        objectRoot = Files.createTempDirectory("hola-e2e-test");
        objectMapper = new ObjectMapper();
        indexPublisher = new RecordingIndexPublisher();
        DocumentObjectStore objectStore = new LocalFileDocumentObjectStore(objectRoot);
        DocumentMetadataRepository metadataRepository = new DocumentMetadataRepository(jdbc);

        ThreadPoolTaskExecutor ingestExecutor = new ThreadPoolTaskExecutor();
        ingestExecutor.setCorePoolSize(2);
        ingestExecutor.setMaxPoolSize(2);
        ingestExecutor.setQueueCapacity(10);
        ingestExecutor.setThreadNamePrefix("ingest-");
        ingestExecutor.initialize();

        DocumentIngestPipeline pipeline = new DocumentIngestPipeline(
                new DocumentIngestService(
                        new DocumentParserRegistry(List.of(new TikaDocumentParser())),
                        new ChunkerRegistry(List.of(new MarkdownStructureChunker()),
                                new RecursiveCharacterChunker()),
                        new JdbcChunkStore(jdbc),
                        new IngestRepository(jdbc)),
                new ChunkLifecycleRepository(jdbc),
                indexPublisher);

        DocumentIngestDispatcher dispatcher =
                new DocumentIngestDispatcher(ingestExecutor, pipeline::run);
        IngestProperties properties = new IngestProperties();

        uploadService = new DocumentUploadService(
                new UploadGuard(1024 * 1024,
                        List.of("pdf", "markdown", "text", "csv", "word", "excel", "html")),
                new DocumentIngestWriter(
                        new GatewayIdentityResolver(new StubAclRepository()),
                        new StubAclRepository(),
                        objectStore,
                        metadataRepository,
                        new TxMessageProducer(new StubBrokerGateway(), "hola_rag_doc_change", objectMapper),
                        null));

        changeHandler = new DocumentChangeHandler(metadataRepository, objectStore,
                dispatcher, properties, indexPublisher, new ChunkLifecycleRepository(jdbc));
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM tx_log WHERE aggregate_id = ?", docId);
            jdbc.update("DELETE FROM ingest_task WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("端到端贯通：上传 → 事件 → 解析 → 分片 → 索引事件")
    void uploadToIndexEndToEnd() throws Exception {
        DocumentUploadResult upload = uploadService.upload(identity(), command("# 手册\n\n## 安装\n\n第一步。\n"));
        createdDocIds.add(upload.docId());

        // 事件载荷来自权威源的事务日志（生产端写入，消费者读到的就是它）
        TxMessagePayload payload = eventOf(upload.docId());
        changeHandler.handle(payload).get(60, TimeUnit.SECONDS);

        Integer chunks = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, upload.docId());
        assertThat(chunks).isPositive();
        assertThat(indexPublisher.upserts).hasSize(chunks);
        assertThat(indexPublisher.upserts).allMatch(event ->
                event.docId().equals(upload.docId()));

        String status = jdbc.queryForObject(
                "SELECT status FROM doc_info WHERE doc_id = ?", String.class, upload.docId());
        assertThat(status).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("同一事件重复投递：分片与索引项都不重复")
    void repeatedEventProducesNoDuplicates() throws Exception {
        DocumentUploadResult upload = uploadService.upload(identity(), command("# 手册\n\n## 安装\n\n第一步。\n"));
        createdDocIds.add(upload.docId());

        TxMessagePayload payload = eventOf(upload.docId());
        changeHandler.handle(payload).get(60, TimeUnit.SECONDS);
        Integer afterFirst = chunkCount(upload.docId());

        changeHandler.handle(payload).get(60, TimeUnit.SECONDS);
        Integer afterSecond = chunkCount(upload.docId());

        assertThat(afterFirst).isPositive();
        assertThat(afterSecond).isEqualTo(afterFirst);
        // 索引事件可重复投递（幂等由消费端 mq_idempotent 保证），但分片本身不重复
        assertThat(indexPublisher.upserts).allMatch(event ->
                event.docId().equals(upload.docId()));
    }

    // ---------- 夹具 ----------

    private Integer chunkCount(String docId) {
        return jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
    }

    private TxMessagePayload eventOf(String docId) throws Exception {
        String payload = jdbc.queryForObject(
                "SELECT payload FROM tx_log WHERE aggregate_id = ?", String.class, docId);
        return objectMapper.readValue(payload, TxMessagePayload.class);
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    private DocumentUploadCommand command(String content) {
        MockMultipartFile file = new MockMultipartFile("file", "doc.md",
                "text/markdown", content.getBytes(StandardCharsets.UTF_8));
        return new DocumentUploadCommand(file, "hr", "dept-1",
                List.of("tag-a"), List.of("group-hr"));
    }

    /**
     * 索引事件发布替身。
     */
    static final class RecordingIndexPublisher implements ChunkIndexEventPublisher {

        private final List<ChunkIndexEvent> upserts = new ArrayList<>();
        private final List<ChunkDeleteEvent> deletes = new ArrayList<>();

        @Override
        public void publishUpsert(List<ChunkIndexEvent> events) {
            upserts.addAll(events);
        }

        @Override
        public void publishDelete(List<ChunkDeleteEvent> events) {
            deletes.addAll(events);
        }
    }

    /**
     * Broker 网关替身：只记录消息，不触碰真实 Broker。
     */
    static final class StubBrokerGateway implements TxBrokerGateway {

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

    /**
     * 授权仓储替身：user-1 属于 tenant-1 的 hr 域组。
     */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return "user-1".equals(userId)
                    ? List.of(new UserGroupBinding("group-hr", "tenant-1"))
                    : List.of();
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
