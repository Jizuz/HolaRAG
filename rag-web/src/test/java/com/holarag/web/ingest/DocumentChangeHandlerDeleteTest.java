package com.holarag.web.ingest;

import com.holarag.common.DocumentOperation;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.web.config.IngestProperties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 文档变更事件的删除分支测试（TDD 红阶段，任务 5.3 / 5.4）。
 *
 * <p>删除事件与写入事件走同一个主题，消费端必须按操作类型分流：
 * 删除事件要<b>清理索引</b>，写入事件要<b>跑入库</b>。分流错了的后果都不直观——
 * 写错会让被删的文档重新出现在检索里。
 */
class DocumentChangeHandlerDeleteTest {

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
    private RecordingIndexPublisher indexPublisher;
    private DocumentChangeHandler handler;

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
        indexPublisher = new RecordingIndexPublisher();
        handler = new DocumentChangeHandler(
                new DocumentMetadataRepository(jdbc),
                new FailingObjectStore(),
                new FailingDispatcher(),
                new IngestProperties(),
                indexPublisher,
                new ChunkLifecycleRepository(jdbc));
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("删除事件：为该文档的全部分片投递删除事件")
    void deleteEventPublishesChunkDeletes() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("DELETED", 2L);
        insertChunk(docId);

        IngestResult result = handler.handle(
                new TxMessagePayload(docId, "tenant-1", 2L, DocumentOperation.DELETE)).join();

        assertThat(indexPublisher.deleted).hasSize(1);
        assertThat(indexPublisher.deleted.get(0).docId()).isEqualTo(docId);
        assertThat(result.status()).isEqualTo("DELETED");
    }

    @Test
    @DisplayName("删除事件：不进入解析流程")
    void deleteEventDoesNotIngest() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("DELETED", 2L);
        insertChunk(docId);

        // 解析调度器一旦被调用即抛断言错误
        handler.handle(new TxMessagePayload(docId, "tenant-1", 2L, DocumentOperation.DELETE)).join();

        assertThat(indexPublisher.upserted).isEmpty();
    }

    @Test
    @DisplayName("过期删除事件被跳过——文档已被恢复则不再清理索引")
    void staleDeleteEventIsSkipped() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("PENDING", 3L);
        insertChunk(docId);

        IngestResult result = handler.handle(
                new TxMessagePayload(docId, "tenant-1", 2L, DocumentOperation.DELETE)).join();

        assertThat(indexPublisher.deleted).isEmpty();
        assertThat(result.status()).isEqualTo("SKIPPED");
    }

    @Test
    @DisplayName("关于已删除文档的写入事件被丢弃——不复活文档")
    void upsertEventForDeletedDocumentIsDropped() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("DELETED", 2L);
        insertChunk(docId);

        IngestResult result = handler.handle(
                new TxMessagePayload(docId, "tenant-1", 2L, DocumentOperation.UPSERT)).join();

        assertThat(result.status()).isEqualTo("SKIPPED");
        assertThat(indexPublisher.upserted).isEmpty();
        assertThat(indexPublisher.deleted).isEmpty();
    }

    private String insertDoc(String status, long version) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, title, biz_domain,"
                + " permission_tag, acl_group, status, content_hash, version)"
                + " VALUES (?, 'tenant-1', ?, 'text', '标题', 'hr',"
                + " CAST(? AS JSON), CAST(? AS JSON), ?, ?, ?)",
                docId, "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]",
                status, "b".repeat(64), version);
        return docId;
    }

    private void insertChunk(String docId) {
        jdbc.update("INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, chunk_strategy,"
                + " tenant_id, biz_domain, permission_tag, acl_group, content_hash, status, version)"
                + " VALUES (?, ?, '正文', 'text', 'recursive-character', 'tenant-1', 'hr',"
                + " CAST(? AS JSON), CAST(? AS JSON), ?, 'DELETED', 2)",
                UUID.randomUUID().toString(), docId, "[\"tag-a\"]", "[\"group-a\"]",
                UUID.randomUUID().toString().replace("-", "") + "0".repeat(32));
    }

    /**
     * 索引事件发布替身：记录投递的分片写入与删除事件。
     */
    private static final class RecordingIndexPublisher implements ChunkIndexEventPublisher {

        private final List<ChunkIndexEvent> upserted = new ArrayList<>();
        private final List<ChunkDeleteEvent> deleted = new ArrayList<>();

        @Override
        public void publishUpsert(List<ChunkIndexEvent> events) {
            upserted.addAll(events);
        }

        @Override
        public void publishDelete(List<ChunkDeleteEvent> events) {
            deleted.addAll(events);
        }
    }

    /**
     * 对象存储替身：被调用即视为不该走到解析路径。
     */
    private static final class FailingObjectStore implements DocumentObjectStore {

        @Override
        public String put(String docId, String fileName, InputStream content, long size,
                          String contentType) {
            throw new AssertionError("不应访问对象存储");
        }

        @Override
        public InputStream open(String objectKey) {
            throw new AssertionError("不应访问对象存储");
        }

        @Override
        public void delete(String objectKey) {
            throw new AssertionError("不应访问对象存储");
        }

        @Override
        public boolean exists(String objectKey) {
            throw new AssertionError("不应访问对象存储");
        }
    }

    /**
     * 解析调度替身：被调用即视为不该走到解析路径。
     */
    private static final class FailingDispatcher extends DocumentIngestDispatcher {

        private FailingDispatcher() {
            super(null, request -> {
                throw new AssertionError("不应进入解析流程");
            });
        }

        @Override
        public CompletableFuture<IngestResult> submit(IngestRequest request) {
            throw new AssertionError("不应进入解析流程");
        }
    }
}
