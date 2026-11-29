package com.holarag.core.ingest;

import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.MarkdownStructureChunker;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.DocumentSource;
import com.holarag.core.parsing.ParseContext;
import com.holarag.core.parsing.TikaDocumentParser;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 入库主链路集成测试（TDD 红阶段，任务 5.1 / 5.2）。
 *
 * <p>串起「解析 → 切分 → 落库」全链路，验证：
 * <ol>
 *   <li>成功后文档置 {@code ACTIVE}，分片按 {@code doc_chunk} 既有字段落库；</li>
 *   <li>分片因缺权限字段被拒时，原因被记录（{@code ingest_task}），而不是只躺在日志里。</li>
 * </ol>
 */
class DocumentIngestIntegrationTest {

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

    @BeforeAll
    static void setUp() {
        try {
            DriverManagerDataSource dataSource = new DriverManagerDataSource(URL, USER, PASSWORD);
            jdbc = new JdbcTemplate(dataSource);
            jdbc.queryForObject("SELECT 1", Integer.class);
            available = true;
        } catch (RuntimeException e) {
            available = false;
        }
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
    @DisplayName("入库成功：文档置 ACTIVE，分片带完整元数据落库")
    void successfulIngestPersistsChunks() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "markdown");

        IngestResult result = service().ingest(request(docId, "markdown", markdown(), "tenant-1"));

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_ACTIVE);
        assertThat(result.chunkCount()).isPositive();
        assertThat(docStatus(docId)).isEqualTo("ACTIVE");
        assertThat(docStatusReason(docId)).isNull();

        List<String> strategies = jdbc.queryForList(
                "SELECT DISTINCT chunk_strategy FROM doc_chunk WHERE doc_id = ?",
                String.class, docId);
        assertThat(strategies).containsExactly("markdown-structure");
        List<String> headingPaths = jdbc.queryForList(
                "SELECT heading_path FROM doc_chunk WHERE doc_id = ?", String.class, docId);
        assertThat(headingPaths).isNotEmpty();
        assertThat(headingPaths).allMatch(path -> path.startsWith("产品手册"));
        assertThat(headingPaths).contains("产品手册/安装");
    }

    @Test
    @DisplayName("分片被拒时记录原因——CHUNK 任务失败并写明缺失字段")
    void rejectedChunksAreRecordedWithReason() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "markdown");

        // 租户为空 → 切分产出的分片缺 tenant_id → 全部被拒
        IngestResult result = service().ingest(request(docId, "markdown", markdown(), ""));

        assertThat(result.chunkCount()).isZero();
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isZero();

        String taskStatus = jdbc.queryForObject(
                "SELECT status FROM ingest_task WHERE doc_id = ? AND task_type = 'CHUNK'",
                String.class, docId);
        String lastError = jdbc.queryForObject(
                "SELECT last_error FROM ingest_task WHERE doc_id = ? AND task_type = 'CHUNK'",
                String.class, docId);
        assertThat(taskStatus).isEqualTo("FAILED");
        assertThat(lastError).contains("租户");
    }

    @Test
    @DisplayName("入库成功后 PARSE 任务标记成功且不累计失败次数")
    void successfulIngestMarksTaskSucceeded() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "markdown");

        service().ingest(request(docId, "markdown", markdown(), "tenant-1"));

        String taskStatus = jdbc.queryForObject(
                "SELECT status FROM ingest_task WHERE doc_id = ? AND task_type = 'PARSE'",
                String.class, docId);
        Integer retryCount = jdbc.queryForObject(
                "SELECT retry_count FROM ingest_task WHERE doc_id = ? AND task_type = 'PARSE'",
                Integer.class, docId);
        assertThat(taskStatus).isEqualTo("SUCCESS");
        assertThat(retryCount).isZero();
    }

    // ---------- 夹具 ----------

    private DocumentIngestService service() {
        return new DocumentIngestService(
                new DocumentParserRegistry(List.of(new TikaDocumentParser())),
                new ChunkerRegistry(List.of(new MarkdownStructureChunker()),
                        new RecursiveCharacterChunker()),
                new JdbcChunkStore(jdbc),
                new IngestRepository(jdbc));
    }

    private IngestRequest request(String docId, String docType, String content, String tenantId) {
        ChunkerContext chunkerContext = new ChunkerContext(
                tenantId, "domain-1", List.of("tag-a"), List.of("group-a"), 512, 64, 32);
        return new IngestRequest(
                docId,
                1L,
                docType,
                new DocumentSource(docId + ".md",
                        new java.io.ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))),
                ParseContext.defaults(),
                chunkerContext);
    }

    private String markdown() {
        return "# 产品手册\n"
                + "\n"
                + "## 安装\n"
                + "\n"
                + "第一步：下载安装包并校验校验和。\n"
                + "\n"
                + "第二步：执行安装脚本，按提示完成配置。\n"
                + "\n"
                + "## 卸载\n"
                + "\n"
                + "运行卸载命令即可清理。\n";
    }

    private String newDocId() {
        return UUID.randomUUID().toString();
    }

    private void insertDocInfo(String docId, String docType) {
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), 'PENDING', ?, 1)
                """,
                docId, "tenant-1", "obj/" + docId, docType, "domain-1",
                "[\"tag-a\"]", "[\"group-a\"]", "0".repeat(64));
    }

    private String docStatus(String docId) {
        return jdbc.queryForObject("SELECT status FROM doc_info WHERE doc_id = ?", String.class, docId);
    }

    private String docStatusReason(String docId) {
        return jdbc.queryForObject("SELECT status_reason FROM doc_info WHERE doc_id = ?",
                String.class, docId);
    }
}
