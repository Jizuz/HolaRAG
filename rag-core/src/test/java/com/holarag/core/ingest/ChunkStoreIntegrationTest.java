package com.holarag.core.ingest;

import com.holarag.core.chunking.Chunk;
import com.holarag.core.chunking.ChunkIdentity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 分片落库集成测试（TDD 红阶段，任务 5.1 / 5.2）。
 *
 * <p>验证切分产物按 {@code doc_chunk} 既有字段落库（不新增表、不新增列），
 * 以及两条硬规则：
 * <ol>
 *   <li>缺 {@code tenant_id} 或 {@code acl_group} 的分片<b>拒绝入库并记录原因</b>
 *       ——这类分片无法参与权限过滤，落库即等于制造不可检索的脏数据；</li>
 *   <li>内容寻址幂等——重复落库不产生重复行。</li>
 * </ol>
 */
class ChunkStoreIntegrationTest {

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
    private JdbcChunkStore store;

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
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("切分产物落库：元数据字段齐备，vector_indexed=0")
    void chunksArePersistedWithCompleteMetadata() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("第一章正文", "markdown-structure", "markdown",
                "产品手册/安装", "tenant-1", "domain-1",
                List.of("tag-a", "tag-b"), List.of("group-a"));
        ChunkWriteResult result = store.save(docId, 3L, List.of(chunk));

        assertThat(result.accepted()).isEqualTo(1);
        assertThat(result.rejected()).isEmpty();

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM doc_chunk WHERE doc_id = ?", docId);
        assertThat(row.get("chunk_text")).isEqualTo("第一章正文");
        assertThat(row.get("chunk_strategy")).isEqualTo("markdown-structure");
        assertThat(row.get("doc_type")).isEqualTo("markdown");
        assertThat(row.get("heading_path")).isEqualTo("产品手册/安装");
        assertThat(row.get("tenant_id")).isEqualTo("tenant-1");
        assertThat(row.get("biz_domain")).isEqualTo("domain-1");
        assertThat(row.get("permission_tag").toString()).contains("tag-a").contains("tag-b");
        assertThat(row.get("acl_group").toString()).contains("group-a");
        // TINYINT(1) 在 JDBC 侧可能映射为 Boolean，用数值比较避免类型差异
        Integer vectorIndexed = jdbc.queryForObject(
                "SELECT vector_indexed FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(vectorIndexed).isZero();
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(3L);
        assertThat(row.get("content_hash")).asString().hasSize(64);
        assertThat(((Number) row.get("occurrence_no")).intValue()).isZero();
    }

    @Test
    @DisplayName("分片标识按 UUIDv5(doc_id + content_hash + occurrence_no) 派生")
    void chunkIdFollowsContentAddressedDerivation() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("正文内容", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        store.save(docId, 1L, List.of(chunk));

        String contentHash = jdbc.queryForObject(
                "SELECT content_hash FROM doc_chunk WHERE doc_id = ?", String.class, docId);
        String chunkId = jdbc.queryForObject(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ?", String.class, docId);
        String expected = new ChunkIdentity().derive(docId, contentHash, 0);

        assertThat(chunkId).isEqualTo(expected);
    }

    @Test
    @DisplayName("同文档两段相同内容产出不同标识且都入库——不因内容哈希相同而互相覆盖")
    void identicalChunksInSameDocAreNotLost() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk first = new Chunk("重复内容", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        Chunk second = new Chunk("重复内容", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        ChunkWriteResult result = store.save(docId, 1L, List.of(first, second));

        assertThat(result.accepted()).isEqualTo(2);
        List<String> chunkIds = jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE doc_id = ? ORDER BY occurrence_no",
                String.class, docId);
        assertThat(chunkIds).hasSize(2).doesNotHaveDuplicates();
        List<Integer> occurrences = jdbc.queryForList(
                "SELECT occurrence_no FROM doc_chunk WHERE doc_id = ? ORDER BY occurrence_no",
                Integer.class, docId);
        assertThat(occurrences).containsExactly(0, 1);
    }

    @Test
    @DisplayName("重复落库幂等——不产生重复分片")
    void repeatedSaveIsIdempotent() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("幂等正文", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        store.save(docId, 1L, List.of(chunk));
        store.save(docId, 1L, List.of(chunk));

        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("重新入库：已失效分片随新版本恢复生效")
    void reingestedChunkBecomesActiveAgain() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("可恢复正文", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        store.save(docId, 1L, List.of(chunk));
        // 模拟软删：分片被置为失效
        jdbc.update("UPDATE doc_chunk SET status = 'DELETED' WHERE doc_id = ?", docId);

        // 恢复：同一内容随新版本重新入库
        store.save(docId, 2L, List.of(chunk));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, version FROM doc_chunk WHERE doc_id = ?", docId);
        assertThat(row.get("status")).isEqualTo("ACTIVE");
        assertThat(((Number) row.get("version")).longValue()).isEqualTo(2L);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isEqualTo(1);
    }

    @Test
    @DisplayName("缺租户的分片被拒绝入库，并记录原因")
    void chunkWithoutTenantIsRejected() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("无租户正文", "recursive-character", "text", "",
                "", "domain-1", List.of("tag-a"), List.of("group-a"));
        ChunkWriteResult result = store.save(docId, 1L, List.of(chunk));

        assertThat(result.accepted()).isZero();
        assertThat(result.rejected()).hasSize(1);
        assertThat(result.rejected().get(0).reason()).contains("租户");
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isZero();
    }

    @Test
    @DisplayName("缺授权组的分片被拒绝入库，并记录原因")
    void chunkWithoutAclGroupIsRejected() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk chunk = new Chunk("无授权组正文", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of());
        ChunkWriteResult result = store.save(docId, 1L, List.of(chunk));

        assertThat(result.accepted()).isZero();
        assertThat(result.rejected()).hasSize(1);
        assertThat(result.rejected().get(0).reason()).contains("授权组");
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isZero();
    }

    @Test
    @DisplayName("部分分片被拒时，正常分片仍落库——拒绝只针对问题分片")
    void validChunksArePersistedWhenOthersRejected() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = newDocId();
        insertDocInfo(docId);
        store = new JdbcChunkStore(jdbc);

        Chunk valid = new Chunk("正常正文", "recursive-character", "text", "",
                "tenant-1", "domain-1", List.of("tag-a"), List.of("group-a"));
        Chunk invalid = new Chunk("缺租户正文", "recursive-character", "text", "",
                "", "domain-1", List.of("tag-a"), List.of("group-a"));
        ChunkWriteResult result = store.save(docId, 1L, List.of(valid, invalid));

        assertThat(result.accepted()).isEqualTo(1);
        assertThat(result.rejected()).hasSize(1);
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE doc_id = ?", Integer.class, docId);
        assertThat(count).isEqualTo(1);
    }

    // ---------- 夹具 ----------

    private String newDocId() {
        return UUID.randomUUID().toString();
    }

    private void insertDocInfo(String docId) {
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), 'PARSING', ?, 1)
                """,
                docId, "tenant-1", "obj/" + docId, "text", "domain-1",
                "[\"tag-a\"]", "[\"group-a\"]", "0".repeat(64));
    }
}
