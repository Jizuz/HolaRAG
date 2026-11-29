package com.holarag.core.ingest;

import com.holarag.core.chunking.Chunk;
import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.DocumentSource;
import com.holarag.core.parsing.ParseContext;
import com.holarag.core.parsing.ParseException;
import com.holarag.core.parsing.ParsedDocument;
import com.holarag.core.parsing.TikaDocumentParser;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 解析失败语义集成测试（TDD 红阶段，任务 2.9）。
 *
 * <p>连真实 MySQL 验证权威状态语义：解析失败时
 * <ol>
 *   <li>{@code doc_info.status} 变为 {@code PARSE_FAILED}；</li>
 *   <li>{@code doc_info.status_reason} 记录失败原因；</li>
 *   <li>{@code doc_chunk} 中<b>没有任何该文档的分片</b>（不产生空分片污染索引）；</li>
 *   <li>{@code ingest_task} 记录失败与重试次数。</li>
 * </ol>
 *
 * <p>MySQL 不可用时跳过（不因缺少外部依赖而使构建失败）。
 */
class DocumentIngestFailureIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    /** 本轮用例创建的文档 ID，结束后清理（doc_chunk 由外键级联删除）。 */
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

    @Test
    @DisplayName("解析失败：文档置 PARSE_FAILED、原因落库、且不写任何分片")
    void parseFailureMarksDocumentAndWritesNoChunk() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "pdf");
        RecordingChunkStore store = new RecordingChunkStore();
        DocumentIngestService service = service(store);

        // 内容是随机二进制：Tika 无法识别为可解析格式 → 解析失败
        byte[] garbage = new byte[512];
        for (int i = 0; i < garbage.length; i++) {
            garbage[i] = (byte) (i * 31 + 7);
        }
        IngestResult result = service.ingest(request(docId, "pdf", garbage));

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_PARSE_FAILED);
        assertThat(docStatus(docId)).isEqualTo("PARSE_FAILED");
        assertThat(docStatusReason(docId)).isNotBlank();
        assertThat(chunkCount(docId)).isZero();
        assertThat(store.saved()).isEmpty();
    }

    @Test
    @DisplayName("解析失败：失败原因可区分（EMPTY_CONTENT 与 PARSE_ERROR 不混淆）")
    void parseFailureRecordsReasonCategory() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "pdf");
        RecordingChunkStore store = new RecordingChunkStore();

        DocumentIngestService service = new DocumentIngestService(
                new DocumentParserRegistry(List.of(new AlwaysEmptyParser())),
                new ChunkerRegistry(List.of(), new RecursiveCharacterChunker()),
                store,
                new IngestRepository(jdbc));

        IngestResult result = service.ingest(request(docId, "pdf", "irrelevant".getBytes()));

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_PARSE_FAILED);
        assertThat(result.reason()).contains("EMPTY_CONTENT");
        assertThat(docStatusReason(docId)).contains("EMPTY_CONTENT");
        assertThat(chunkCount(docId)).isZero();
    }

    @Test
    @DisplayName("解析失败可重试：重试次数被记录，且仍不产生分片")
    void parseFailureIsRetryableAndCountsRetries() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "pdf");
        RecordingChunkStore store = new RecordingChunkStore();
        DocumentIngestService service = service(store);
        byte[] garbage = new byte[512];
        for (int i = 0; i < garbage.length; i++) {
            garbage[i] = (byte) (i * 17 + 3);
        }

        service.ingest(request(docId, "pdf", garbage));
        service.ingest(request(docId, "pdf", garbage));

        assertThat(taskRetryCount(docId, "PARSE")).isEqualTo(2);
        assertThat(taskStatus(docId, "PARSE")).isEqualTo("FAILED");
        assertThat(chunkCount(docId)).isZero();
    }

    @Test
    @DisplayName("超出解析上限按失败处理，原因落库（页数超限）")
    void limitExceededIsRecordedAsFailure() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId, "pdf");
        RecordingChunkStore store = new RecordingChunkStore();

        // 页数上限 2 的 PDF（6 页）→ 超限
        ChunkerContext chunkerContext = new ChunkerContext(
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"), 512, 64, 32);
        IngestRequest request = new IngestRequest(
                docId, 1L, "pdf",
                new DocumentSource(docId + ".pdf", new java.io.ByteArrayInputStream(pdfWithPages(6))),
                new ParseContext(2, 0, 0),
                chunkerContext);

        IngestResult result = service(store).ingest(request);

        assertThat(result.status()).isEqualTo(IngestResult.STATUS_PARSE_FAILED);
        assertThat(result.reason()).contains("页数");
        assertThat(docStatus(docId)).isEqualTo("PARSE_FAILED");
        assertThat(docStatusReason(docId)).contains("页数");
        assertThat(chunkCount(docId)).isZero();
        assertThat(store.saved()).isEmpty();
    }

    /**
     * 造一个指定页数的 PDF。
     */
    private static byte[] pdfWithPages(int pages) {
        try (org.apache.pdfbox.pdmodel.PDDocument document =
                     new org.apache.pdfbox.pdmodel.PDDocument()) {
            for (int i = 0; i < pages; i++) {
                org.apache.pdfbox.pdmodel.PDPage page =
                        new org.apache.pdfbox.pdmodel.PDPage();
                document.addPage(page);
                try (org.apache.pdfbox.pdmodel.PDPageContentStream content =
                             new org.apache.pdfbox.pdmodel.PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(
                            org.apache.pdfbox.pdmodel.font.PDType1Font.HELVETICA, 12);
                    content.newLineAtOffset(72, 700);
                    content.showText("Page " + (i + 1));
                    content.endText();
                }
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        } catch (java.io.IOException e) {
            throw new IllegalStateException("构造测试 PDF 失败", e);
        }
    }

    @Test
    @DisplayName("解析失败不影响其他文档——失败语义按文档隔离")
    void parseFailureIsIsolatedPerDocument() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String failedDoc = newDocId();
        String otherDoc = newDocId();
        insertDocInfo(failedDoc, "pdf");
        insertDocInfo(otherDoc, "text");
        RecordingChunkStore store = new RecordingChunkStore();
        DocumentIngestService service = service(store);

        byte[] garbage = new byte[256];
        for (int i = 0; i < garbage.length; i++) {
            garbage[i] = (byte) (i * 13 + 5);
        }
        service.ingest(request(failedDoc, "pdf", garbage));

        assertThat(docStatus(failedDoc)).isEqualTo("PARSE_FAILED");
        assertThat(docStatus(otherDoc)).isEqualTo("PENDING");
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

    // ---------- 夹具 ----------

    private DocumentIngestService service(ChunkStore store) {
        return new DocumentIngestService(
                new DocumentParserRegistry(List.of(new TikaDocumentParser())),
                new ChunkerRegistry(List.of(), new RecursiveCharacterChunker()),
                store,
                new IngestRepository(jdbc));
    }

    private IngestRequest request(String docId, String docType, byte[] content) {
        ChunkerContext chunkerContext = new ChunkerContext(
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"), 512, 64, 32);
        return new IngestRequest(
                docId,
                1L,
                docType,
                new DocumentSource(docId + "." + docType, new java.io.ByteArrayInputStream(content)),
                ParseContext.defaults(),
                chunkerContext);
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

    private Integer chunkCount(String docId) {
        return jdbc.queryForObject("SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?",
                Integer.class, docId);
    }

    private Integer taskRetryCount(String docId, String taskType) {
        return jdbc.queryForObject(
                "SELECT retry_count FROM ingest_task WHERE doc_id = ? AND task_type = ?",
                Integer.class, docId, taskType);
    }

    private String taskStatus(String docId, String taskType) {
        return jdbc.queryForObject(
                "SELECT status FROM ingest_task WHERE doc_id = ? AND task_type = ?",
                String.class, docId, taskType);
    }

    /**
 * 记录型分片存储：用于断言「失败路径下没有落任何分片」。
     */
    static final class RecordingChunkStore implements ChunkStore {
        private final List<Chunk> saved = new ArrayList<>();

        @Override
        public ChunkWriteResult save(String docId, long version, List<Chunk> chunks) {
            saved.addAll(chunks);
            return new ChunkWriteResult(chunks.size(), List.of());
        }

        List<Chunk> saved() {
            return saved;
        }
    }

    /**
 * 恒定产出空正文的解析器：模拟扫描件无文本层。
     */
    static final class AlwaysEmptyParser implements com.holarag.core.parsing.DocumentParser {
        @Override
        public ParsedDocument parse(DocumentSource source, ParseContext context) {
            throw new ParseException(ParseException.Reason.EMPTY_CONTENT,
                    "解析后正文为空（可能为扫描件无文本层，待 OCR）");
        }

        @Override
        public boolean supports(String docType) {
            return true;
        }
    }
}
