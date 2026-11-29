package com.holarag.web.ingest;

import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.MarkdownStructureChunker;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentIngestService;
import com.holarag.core.ingest.IngestRepository;
import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;
import com.holarag.core.ingest.JdbcChunkStore;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.DocumentSource;
import com.holarag.core.parsing.ParseContext;
import com.holarag.core.parsing.TikaDocumentParser;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 入库流水线集成测试（TDD 红阶段，任务 3.1）。
 *
 * <p>验证「事件 → 分片」的推进语义：
 * <ul>
 *   <li>分片落库且标记为尚未写入向量索引；</li>
 *   <li><b>重复消费同一事件不产生重复分片</b>（内容寻址幂等）；</li>
 *   <li>解析失败不产生分片，失败状态与原因被记录。</li>
 * </ul>
 */
class DocumentIngestPipelineIntegrationTest {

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
    private DocumentIngestPipeline pipeline;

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
        indexPublisher = new RecordingIndexPublisher();
        pipeline = new DocumentIngestPipeline(
                new DocumentIngestService(
                        new DocumentParserRegistry(List.of(new TikaDocumentParser())),
                        new ChunkerRegistry(List.of(new MarkdownStructureChunker()),
                                new RecursiveCharacterChunker()),
                        new JdbcChunkStore(jdbc),
                        new IngestRepository(jdbc)),
                new ChunkLifecycleRepository(jdbc),
                indexPublisher);
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
            jdbc.update("DELETE FROM ingest_task WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("事件推进出分片：落库且标记为尚未写入向量索引")
    void eventProducesChunks() {
        String docId = insertDoc();
        createdDocIds.add(docId);

        IngestResult result = pipeline.run(request(docId, 1L));

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_ACTIVE);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isPositive();
        Integer vectorIndexed = jdbc.queryForObject(
                "SELECT vector_indexed FROM doc_chunk WHERE doc_id = ? LIMIT 1", Integer.class, docId);
        assertThat(vectorIndexed).isZero();
    }

    @Test
    @DisplayName("重复消费同一事件不产生重复分片")
    void repeatedEventDoesNotDuplicateChunks() {
        String docId = insertDoc();
        createdDocIds.add(docId);

        pipeline.run(request(docId, 1L));
        Integer afterFirst = chunkCount(docId);
        pipeline.run(request(docId, 1L));
        Integer afterSecond = chunkCount(docId);

        assertThat(afterFirst).isPositive();
        assertThat(afterSecond).isEqualTo(afterFirst);
    }

    @Test
    @DisplayName("解析失败不产生分片，失败状态与原因被记录")
    void failedParseProducesNoChunks() {
        String docId = insertDoc();
        createdDocIds.add(docId);

        // 二进制垃圾内容：Tika 探测为 octet-stream → 不受支持的类型 → 解析失败
        IngestResult result = pipeline.run(binaryRequest(docId, 1L));

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_PARSE_FAILED);
        assertThat(chunkCount(docId)).isZero();
        String status = jdbc.queryForObject(
                "SELECT status FROM doc_info WHERE doc_id = ?", String.class, docId);
        assertThat(status).isEqualTo("PARSE_FAILED");
    }

    @Test
    @DisplayName("入库成功后为每条分片投递索引事件")
    void indexEventsPublishedForNewChunks() {
        String docId = insertDoc();
        createdDocIds.add(docId);

        pipeline.run(request(docId, 1L));

        assertThat(indexPublisher.upserts).isNotEmpty();
        assertThat(indexPublisher.upserts).allMatch(event ->
                event.docId().equals(docId) && event.version() == 1L);
    }

    // ---------- 夹具 ----------

    /**
     * 索引事件发布替身：记录投递内容，便于断言。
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

    private Integer chunkCount(String docId) {
        return jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
    }

    private IngestRequest request(String docId, long version) {
        return request(docId, version, "# 手册\n\n## 安装\n\n第一步。\n");
    }

    /**
     * 构造一个必然解析失败的请求：无法识别的二进制内容 + 无扩展名提示。
     */
    private IngestRequest binaryRequest(String docId, long version) {
        byte[] garbage = new byte[512];
        for (int i = 0; i < garbage.length; i++) {
            garbage[i] = (byte) (i * 37 + 11);
        }
        ChunkerContext chunkerContext = new ChunkerContext(
                "tenant-1", "hr", List.of("tag-a"), List.of("group-a"), 512, 64, 32);
        return new IngestRequest(
                docId, version, "markdown",
                new DocumentSource(docId + ".dat", new ByteArrayInputStream(garbage)),
                ParseContext.defaults(),
                chunkerContext);
    }

    private IngestRequest request(String docId, long version, String content) {
        ChunkerContext chunkerContext = new ChunkerContext(
                "tenant-1", "hr", List.of("tag-a"), List.of("group-a"), 512, 64, 32);
        return new IngestRequest(
                docId, version, "markdown",
                new DocumentSource(docId + ".md", new ByteArrayInputStream(
                        content.getBytes(StandardCharsets.UTF_8))),
                ParseContext.defaults(),
                chunkerContext);
    }

    private String insertDoc() {
        String docId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, 'markdown', 'hr', CAST(? AS JSON), CAST(? AS JSON), 'PENDING', ?, 1)
                """,
                docId, "tenant-1", "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]",
                "0".repeat(64));
        return docId;
    }
}
