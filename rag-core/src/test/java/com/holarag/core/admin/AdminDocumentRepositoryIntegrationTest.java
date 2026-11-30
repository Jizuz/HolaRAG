package com.holarag.core.admin;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 知识库管理面读取集成测试（TDD 红阶段，任务 1.2 / 1.3）。
 *
 * <p>管理面读的是权威源，<b>范围收窄必须发生在 SQL 里</b>而不是应用层过滤：
 * 应用层过滤意味着先把全租户文档拉进内存再丢弃，既浪费也泄露。
 * 因此这里验证的是「不可见的文档根本没被查出来」。
 */
class AdminDocumentRepositoryIntegrationTest {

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
    /** 每个用例一个独立租户：避免与库里其它数据互相干扰。 */
    private String tenant;

    @BeforeEach
    void assignTenant() {
        tenant = "admin-test-" + UUID.randomUUID().toString().substring(0, 8);
    }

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
    @DisplayName("分页列表只返回可见业务域的文档")
    void listOnlyReturnsVisibleBizDomains() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc(tenant, "可见文档", "hr", "ACTIVE");
        insertDoc(tenant, "不可见文档", "secret", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, null, null, 0, 20));

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).extracting(AdminDocument::title).containsExactly("可见文档");
    }

    @Test
    @DisplayName("跨租户的文档不可见")
    void otherTenantDocumentsAreInvisible() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc("other-tenant", "别的租户", "hr", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, null, null, 0, 20));

        assertThat(page.items()).isEmpty();
    }

    @Test
    @DisplayName("已删除文档默认不出现在列表中")
    void deletedDocumentsExcludedByDefault() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc(tenant, "在用文档", "hr", "ACTIVE");
        insertDoc(tenant, "已删文档", "hr", "DELETED");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, null, null, 0, 20));

        assertThat(page.items()).extracting(AdminDocument::title).containsExactly("在用文档");
    }

    @Test
    @DisplayName("按状态筛选可取出已删除文档")
    void filterByStatusReturnsDeleted() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc(tenant, "在用文档", "hr", "ACTIVE");
        insertDoc(tenant, "已删文档", "hr", "DELETED");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, "DELETED", null, 0, 20));

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).extracting(AdminDocument::title).containsExactly("已删文档");
    }

    @Test
    @DisplayName("按标题关键字筛选")
    void filterByTitleKeyword() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc(tenant, "员工手册", "hr", "ACTIVE");
        insertDoc(tenant, "报销制度", "hr", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, null, "手册", 0, 20));

        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).extracting(AdminDocument::title).containsExactly("员工手册");
    }

    @Test
    @DisplayName("分页总数反映全部命中数而非当前页条数")
    void totalReflectsAllMatches() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        for (int i = 0; i < 5; i++) {
            insertDoc(tenant, "文档" + i, "hr", "ACTIVE");
        }

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of("hr"), null, null, null, 0, 2));

        assertThat(page.total()).isEqualTo(5);
        assertThat(page.items()).hasSize(2);
    }

    @Test
    @DisplayName("可见范围为空时列表为空")
    void emptyVisibilityYieldsEmptyPage() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        insertDoc(tenant, "任意文档", "hr", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);
        AdminDocumentPage page = repository.findPage(
                new AdminDocumentQuery(tenant, Set.of(), null, null, null, 0, 20));

        assertThat(page.total()).isZero();
        assertThat(page.items()).isEmpty();
    }

    @Test
    @DisplayName("详情：可见文档可查出且带权限字段")
    void detailReturnsVisibleDocument() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc(tenant, "员工手册", "hr", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);

        assertThat(repository.findByDocId(docId, tenant, Set.of("hr"))).isPresent();
        AdminDocument document = repository.findByDocId(docId, tenant, Set.of("hr")).orElseThrow();
        assertThat(document.title()).isEqualTo("员工手册");
        assertThat(document.permissionTags()).containsExactly("tag-a");
        assertThat(document.aclGroups()).containsExactly("group-a");
        assertThat(document.status()).isEqualTo("ACTIVE");
    }

    @Test
    @DisplayName("详情：业务域不可见时查不到")
    void detailHiddenWhenBizDomainNotVisible() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc(tenant, "机密文档", "secret", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);

        assertThat(repository.findByDocId(docId, tenant, Set.of("hr"))).isEmpty();
    }

    @Test
    @DisplayName("详情：跨租户时查不到")
    void detailHiddenForOtherTenant() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc("other-tenant", "别的租户", "hr", "ACTIVE");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);

        assertThat(repository.findByDocId(docId, tenant, Set.of("hr"))).isEmpty();
    }

    @Test
    @DisplayName("分片统计只计生效分片")
    void chunkCountOnlyCountsActiveChunks() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String docId = insertDoc(tenant, "员工手册", "hr", "ACTIVE");
        insertChunk(docId, "ACTIVE");
        insertChunk(docId, "ACTIVE");
        insertChunk(docId, "DELETED");

        AdminDocumentRepository repository = new AdminDocumentRepository(jdbc);

        AdminDocument document = repository.findByDocId(docId, tenant, Set.of("hr")).orElseThrow();
        assertThat(document.chunkCount()).isEqualTo(2);
    }

    private String insertDoc(String tenantId, String title, String bizDomain, String status) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, title, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, 'text', ?, ?, CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)
                """,
                docId, tenantId, "obj/" + docId, title, bizDomain,
                "[\"tag-a\"]", "[\"group-a\"]", status, "d".repeat(64));
        return docId;
    }

    private void insertChunk(String docId, String status) {
        jdbc.update("""
                INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, chunk_strategy,
                                       tenant_id, biz_domain, permission_tag, acl_group,
                                       content_hash, status, version)
                VALUES (?, ?, '正文', 'text', 'recursive-character', 'tenant-1', 'hr',
                        CAST(? AS JSON), CAST(? AS JSON), ?, ?, 1)
                """,
                UUID.randomUUID().toString(), docId, "[\"tag-a\"]", "[\"group-a\"]",
                UUID.randomUUID().toString().replace("-", "") + "0".repeat(32), status);
    }
}
