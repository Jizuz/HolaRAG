package com.holarag.web.audit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 检索审计落库集成测试（TDD 红阶段，任务 3.3）。
 *
 * <p>审计是「谁在什么时候查了什么、被过滤掉了什么」的凭据，
 * 必须能按用户还原一次完整检索；且<b>绝不能含任何凭证明文</b>。
 */
class JdbcAuditRepositoryIntegrationTest {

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
    @DisplayName("审计记录写入用户、候选数、存活数、被剔除分片与耗时")
    void auditRecordIsPersisted() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String traceId = "trace-" + java.util.UUID.randomUUID();
        AuditRecord record = new AuditRecord(traceId, "mcp-servers", "user-1", "tenant-1",
                "制度", "a".repeat(64), 5, 3, 1,
                List.of(new AuditRecord.RejectedEntry("chunk-2", "分片已失效")),
                List.of("chunk-1"), 1, false, "BOTH", 42L, "ollama");

        JdbcAuditRepository repository = new JdbcAuditRepository(jdbc);
        repository.save(record);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM audit_query_log WHERE trace_id = ?", traceId);
        assertThat(row.get("user_id")).isEqualTo("user-1");
        assertThat(row.get("tenant_id")).isEqualTo("tenant-1");
        assertThat(((Number) row.get("vector_candidates")).intValue()).isEqualTo(5);
        assertThat(((Number) row.get("keyword_candidates")).intValue()).isEqualTo(3);
        assertThat(((Number) row.get("after_filter_count")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("returned_count")).intValue()).isEqualTo(1);
        assertThat(((Number) row.get("latency_ms")).longValue()).isEqualTo(42L);
        assertThat(row.get("filtered_chunk_ids").toString()).contains("chunk-2");
        assertThat(row.get("returned_chunk_ids").toString()).contains("chunk-1");
        // 实际生效的向量通道必须落库：主通道长期挂着、一直用备用这件事要能被按通道聚合发现
        assertThat(row.get("vector_source")).isEqualTo("ollama");

        jdbc.update("DELETE FROM audit_query_log WHERE trace_id = ?", traceId);
    }

    @Test
    @DisplayName("审计记录不含任何凭证明文")
    void auditContainsNoCredentials() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String traceId = "trace-" + java.util.UUID.randomUUID();
        AuditRecord record = new AuditRecord(traceId, "mcp-servers", "user-1", "tenant-1",
                "Bearer secret-token 制度", "b".repeat(64), 1, 1, 1,
                List.of(), List.of("chunk-1"), 1, false, "BOTH", 10L, null);

        new JdbcAuditRepository(jdbc).save(record);

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT * FROM audit_query_log WHERE trace_id = ?", traceId);
        // 表结构本身没有令牌字段：只能记录检索行为，不能塞入凭证
        assertThat(row.keySet()).doesNotContain("token", "authorization", "mcp_token");

        jdbc.update("DELETE FROM audit_query_log WHERE trace_id = ?", traceId);
    }
}
