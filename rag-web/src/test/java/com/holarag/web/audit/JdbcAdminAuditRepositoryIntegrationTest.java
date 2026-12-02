package com.holarag.web.audit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 管理操作审计落库集成测试（任务 2.2）。
 *
 * <p>审计是「谁在什么时候对哪个文档做了什么、结果如何」的凭据，
 * 必须能按操作者与文档还原；且<b>绝不能含任何凭证明文</b>。
 */
class JdbcAdminAuditRepositoryIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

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

    @Test
    @DisplayName("审计记录写入操作者、租户、业务域、文档、操作类型与结果")
    void adminAuditRecordIsPersisted() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String traceId = "trace-" + UUID.randomUUID();
        String docId = UUID.randomUUID().toString();

        JdbcAdminAuditRepository repository = new JdbcAdminAuditRepository(jdbc);
        repository.save(new AdminAuditRecord(traceId, "user-1", "tenant-1", "hr", docId,
                "DELETE", "OK", Map.of("version", 2)));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM audit_admin_log WHERE trace_id = ?", traceId);
        assertThat(row.get("user_id")).isEqualTo("user-1");
        assertThat(row.get("tenant_id")).isEqualTo("tenant-1");
        assertThat(row.get("biz_domain")).isEqualTo("hr");
        assertThat(row.get("doc_id")).isEqualTo(docId);
        assertThat(row.get("operation")).isEqualTo("DELETE");
        assertThat(row.get("outcome")).isEqualTo("OK");
        assertThat(row.get("detail").toString()).contains("version");

        jdbc.update("DELETE FROM audit_admin_log WHERE trace_id = ?", traceId);
    }

    @Test
    @DisplayName("被拒绝的操作同样落库，结果为 DENIED 且带原因")
    void deniedOperationIsPersisted() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String traceId = "trace-" + UUID.randomUUID();

        JdbcAdminAuditRepository repository = new JdbcAdminAuditRepository(jdbc);
        repository.save(new AdminAuditRecord(traceId, "user-2", "tenant-1", null, null,
                "DELETE", "DENIED", Map.of("reason", "缺少业务域写授权")));

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM audit_admin_log WHERE trace_id = ?", traceId);
        assertThat(row.get("outcome")).isEqualTo("DENIED");
        assertThat(row.get("detail").toString()).contains("缺少业务域写授权");
        assertThat(row.get("doc_id")).isNull();

        jdbc.update("DELETE FROM audit_admin_log WHERE trace_id = ?", traceId);
    }
}
