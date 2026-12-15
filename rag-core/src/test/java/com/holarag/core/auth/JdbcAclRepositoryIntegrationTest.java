package com.holarag.core.auth;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 授权组读取的集成测试。
 *
 * <p><b>为什么必须覆盖「多个组」</b>：可见范围的计算要按授权组集合查
 * （{@code group_id IN (...)}）。单组时恰好不报错，<b>多组时才会炸</b>——
 * 而「多组」恰恰是权限计算最常见的形态。这类 bug 在单条测试里永远测不出来。
 */
class JdbcAclRepositoryIntegrationTest {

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
    @DisplayName("多个授权组的业务域与权限标签一次取回")
    void multipleGroupsAreQueriedInOneStatement() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        String groupA = "itest-group-a-" + suffix;
        String groupB = "itest-group-b-" + suffix;
        insertGroup(groupA, "hr", "[\"tag-a\"]");
        insertGroup(groupB, "finance", "[\"tag-b\"]");
        try {
            JdbcAclRepository repository = new JdbcAclRepository(jdbc);

            Set<String> domains = repository.findGroupBizDomains(List.of(groupA, groupB));
            Set<String> tags = repository.findGroupPermissionTags(List.of(groupA, groupB));

            assertThat(domains).containsExactlyInAnyOrder("hr", "finance");
            assertThat(tags).containsExactlyInAnyOrder("tag-a", "tag-b");
        } finally {
            jdbc.update("DELETE FROM acl_group WHERE group_id IN (?, ?)", groupA, groupB);
        }
    }

    @Test
    @DisplayName("单个授权组同样可查")
    void singleGroupIsQueried() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        String group = "itest-group-" + UUID.randomUUID().toString().substring(0, 8);
        insertGroup(group, "hr", "[\"tag-a\"]");
        try {
            JdbcAclRepository repository = new JdbcAclRepository(jdbc);

            assertThat(repository.findGroupBizDomains(List.of(group))).containsExactly("hr");
            assertThat(repository.findGroupPermissionTags(List.of(group))).containsExactly("tag-a");
        } finally {
            jdbc.update("DELETE FROM acl_group WHERE group_id = ?", group);
        }
    }

    private static void insertGroup(String groupId, String bizDomain, String permissionTags) {
        jdbc.update("""
                INSERT INTO acl_group (group_id, group_name, tenant_id, biz_domain, permission_tag, enabled)
                VALUES (?, ?, 'tenant-itest', ?, ?, 1)
                ON DUPLICATE KEY UPDATE biz_domain = VALUES(biz_domain),
                                        permission_tag = VALUES(permission_tag)
                """, groupId, groupId, bizDomain, permissionTags);
    }
}
