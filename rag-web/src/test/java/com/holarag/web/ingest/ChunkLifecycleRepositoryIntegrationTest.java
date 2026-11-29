package com.holarag.web.ingest;

import com.holarag.core.ingest.ChunkLifecycleRepository;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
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
 * 内容级去重判定测试（TDD 红阶段，任务 3.6）。
 *
 * <p><b>占位指纹不得参与判定</b>：待解析文档的 {@code content_hash} 是固定占位值（全 0），
 * 若查重不限定状态，所有尚未解析的文档会被误判成「内容重复」。
 */
class ChunkLifecycleRepositoryIntegrationTest {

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
    @DisplayName("同租户存在相同正文的生效文档时判定为重复")
    void activeDocumentWithSameHashIsDuplicate() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String hash = "a".repeat(64);
        String docId = insertDoc("tenant-1", hash, "ACTIVE");

        ChunkLifecycleRepository repository = new ChunkLifecycleRepository(jdbc);

        assertThat(repository.existsActiveDocumentByContentHash("tenant-1", hash, "other-doc"))
                .isTrue();
    }

    @Test
    @DisplayName("未解析文档的占位指纹不参与去重判定")
    void pendingDocumentWithPlaceholderHashIsNotDuplicate() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String placeholder = "0".repeat(64);
        insertDoc("tenant-1", placeholder, "PENDING");

        ChunkLifecycleRepository repository = new ChunkLifecycleRepository(jdbc);

        assertThat(repository.existsActiveDocumentByContentHash("tenant-1", placeholder, "other-doc"))
                .isFalse();
    }

    @Test
    @DisplayName("跨租户的相同正文不算重复")
    void otherTenantSameHashIsNotDuplicate() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String hash = "b".repeat(64);
        insertDoc("tenant-1", hash, "ACTIVE");

        ChunkLifecycleRepository repository = new ChunkLifecycleRepository(jdbc);

        assertThat(repository.existsActiveDocumentByContentHash("tenant-2", hash, "other-doc"))
                .isFalse();
    }

    @Test
    @DisplayName("自身不参与判定")
    void selfIsExcluded() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String hash = "c".repeat(64);
        String docId = insertDoc("tenant-1", hash, "ACTIVE");

        ChunkLifecycleRepository repository = new ChunkLifecycleRepository(jdbc);

        assertThat(repository.existsActiveDocumentByContentHash("tenant-1", hash, docId)).isFalse();
    }

    private String insertDoc(String tenantId, String contentHash, String status) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, 'text', 'hr', CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)
                """,
                docId, tenantId, "obj/" + docId, "[\"tag-a\"]", "[\"group-a\"]",
                status, contentHash);
        return docId;
    }
}
