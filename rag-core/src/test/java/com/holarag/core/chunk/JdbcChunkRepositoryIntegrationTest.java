package com.holarag.core.chunk;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 分片回表集成测试（TDD 红阶段，任务 2.3）。
 *
 * <p>回表是检索的最后一道闸门，必须拿到<b>权威源</b>的状态、版本与权限字段——
 * 缺任何一项，回表校验就形同虚设。
 */
class JdbcChunkRepositoryIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final java.util.List<String> createdDocIds = new java.util.ArrayList<>();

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
    @DisplayName("回表返回正文、状态、版本、租户与权限字段")
    void findByIdsReturnsAuthoritativeFields() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc();
        String chunkId = insertChunk(docId, "回表正文", "ACTIVE", 2L);

        JdbcChunkRepository repository = new JdbcChunkRepository(jdbc);
        List<ChunkRecord> records = repository.findByIds(List.of(chunkId));

        assertThat(records).hasSize(1);
        ChunkRecord record = records.get(0);
        assertThat(record.content()).isEqualTo("回表正文");
        assertThat(record.status()).isEqualTo("ACTIVE");
        assertThat(record.version()).isEqualTo(2L);
        assertThat(record.docVersion()).isEqualTo(2L);
        assertThat(record.tenantId()).isEqualTo("tenant-1");
        assertThat(record.bizDomain()).isEqualTo("hr");
        assertThat(record.permissionTags()).containsExactly("tag-a");
        assertThat(record.aclGroups()).containsExactly("group-a");
    }

    @Test
    @DisplayName("不存在的分片标识不返回行")
    void unknownChunkIdReturnsNothing() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");

        JdbcChunkRepository repository = new JdbcChunkRepository(jdbc);

        assertThat(repository.findByIds(List.of(UUID.randomUUID().toString()))).isEmpty();
    }

    @Test
    @DisplayName("空标识列表不触发查询")
    void emptyIdsReturnNothing() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");

        JdbcChunkRepository repository = new JdbcChunkRepository(jdbc);

        assertThat(repository.findByIds(List.of())).isEmpty();
    }

    private String insertDoc() {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, 'tenant-1', ?, 'text', 'hr', CAST(? AS JSON), CAST(? AS JSON), 'ACTIVE', ?, 2)
                """,
                docId, "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]", "a".repeat(64));
        return docId;
    }

    private String insertChunk(String docId, String content, String status, long version) {
        String chunkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, heading_path,
                                       chunk_strategy, tenant_id, biz_domain, permission_tag, acl_group,
                                       content_hash, occurrence_no, vector_indexed, status, version)
                VALUES (?, ?, ?, 'text', '标题/小节', 'recursive-character', 'tenant-1', 'hr',
                        CAST(? AS JSON), CAST(? AS JSON), ?, 0, 0, ?, ?)
                """,
                chunkId, docId, content, "[\"tag-a\"]", "[\"group-a\"]",
                java.util.UUID.randomUUID().toString().replace("-", ""), status, version);
        return chunkId;
    }
}
