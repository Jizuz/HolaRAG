package com.holarag.web.ingest;

import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.MarkdownStructureChunker;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.DocumentIngestService;
import com.holarag.core.ingest.IngestRepository;
import com.holarag.core.ingest.IngestRequest;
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
 * 旧版本分片失效测试（TDD 红阶段，任务 3.3）。
 *
 * <p>文档内容变更后，旧版本分片若不显式失效，会持续参与召回——
 * 用户看到的是**已删除的旧内容**。这是 V1.0 必修项，不是优化项（README §2.5.1）。
 *
 * <p>断言两条硬规则：
 * <ol>
 *   <li>权威源里旧版本分片被置为失效；</li>
 *   <li>失效分片产生删除事件——<b>不得以「已失效」为由跳过索引侧清理</b>。</li>
 * </ol>
 */
class ChunkVersionInvalidationIntegrationTest {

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
    @DisplayName("新版本落库后旧版本分片被置为失效")
    void olderVersionChunksAreInvalidated() {
        String docId = insertDoc();
        createdDocIds.add(docId);
        pipeline.run(request(docId, 1L));
        List<String> firstVersionChunks = chunkIds(docId, 1L);
        assertThat(firstVersionChunks).isNotEmpty();

        bumpVersion(docId, 2L);
        pipeline.run(request(docId, 2L));

        List<String> activeOld = jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ? AND version = 1 AND status = 'ACTIVE'",
                String.class, docId);
        assertThat(activeOld).isEmpty();
        List<String> deletedOld = jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ? AND version = 1 AND status = 'DELETED'",
                String.class, docId);
        assertThat(deletedOld).containsExactlyInAnyOrderElementsOf(firstVersionChunks);
    }

    @Test
    @DisplayName("失效分片产生删除事件——不得跳过索引侧清理")
    void invalidatedChunksProduceDeleteEvents() {
        String docId = insertDoc();
        createdDocIds.add(docId);
        pipeline.run(request(docId, 1L));
        List<String> firstVersionChunks = chunkIds(docId, 1L);

        bumpVersion(docId, 2L);
        pipeline.run(request(docId, 2L));

        assertThat(indexPublisher.deletes).isNotEmpty();
        assertThat(indexPublisher.deletes).allMatch(event ->
                event.docId().equals(docId) && firstVersionChunks.contains(event.chunkId()));
    }

    @Test
    @DisplayName("删除事件先于写入事件投递——避免新旧版本同时可召回")
    void deleteEventsArePublishedBeforeUpserts() {
        String docId = insertDoc();
        createdDocIds.add(docId);
        pipeline.run(request(docId, 1L));
        indexPublisher.order.clear();

        bumpVersion(docId, 2L);
        pipeline.run(request(docId, 2L));

        assertThat(indexPublisher.order).isNotEmpty();
        assertThat(indexPublisher.order.get(0)).isEqualTo("DELETE");
    }

    // ---------- 夹具 ----------

    private List<String> chunkIds(String docId, long version) {
        return jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ? AND version = ?",
                String.class, docId, version);
    }

    private void bumpVersion(String docId, long version) {
        jdbc.update("UPDATE doc_info SET version = ? WHERE doc_id = ?", version, docId);
    }

    /**
     * 构造解析请求。<b>每个版本用不同正文</b>——内容寻址下正文相同则 chunk_id 相同，
     * 分片会被原地更新（版本推进），根本不会产生「旧版本分片」这条失效路径。
     */
    private IngestRequest request(String docId, long version) {
        String content = "# 手册\n\n## 安装\n\n第 " + version + " 版内容。\n";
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

    /**
     * 索引事件发布替身：记录投递顺序，便于断言「先删后写」。
     */
    static final class RecordingIndexPublisher implements ChunkIndexEventPublisher {

        private final List<ChunkIndexEvent> upserts = new ArrayList<>();
        private final List<ChunkDeleteEvent> deletes = new ArrayList<>();
        private final List<String> order = new ArrayList<>();

        @Override
        public void publishUpsert(List<ChunkIndexEvent> events) {
            upserts.addAll(events);
            order.add("UPSERT");
        }

        @Override
        public void publishDelete(List<ChunkDeleteEvent> events) {
            deletes.addAll(events);
            order.add("DELETE");
        }
    }
}
