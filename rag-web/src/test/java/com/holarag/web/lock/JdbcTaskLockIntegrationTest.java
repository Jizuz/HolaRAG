package com.holarag.web.lock;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 定时任务互斥锁的集成测试。
 *
 * <p><b>为什么必须测</b>：锁拿不到时任务会「静默跳过」——
 * 日志只有一行 ERROR，功能上表现为「兜底机制一直没生效」，
 * 很容易被误判成「本来就没有数据要补」。
 */
class JdbcTaskLockIntegrationTest {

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
    @DisplayName("首次抢锁成功，重复抢锁被拒")
    void lockIsExclusive() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        JdbcTaskLock lock = new JdbcTaskLock(jdbc);
        String task = "itest-task-" + java.util.UUID.randomUUID();

        try {
            assertThat(lock.tryLock(task)).isTrue();
            // 同一时刻另一个实例再来抢 → 必须失败（否则并发执行破坏性操作）
            assertThat(lock.tryLock(task)).isFalse();
        } finally {
            lock.unlock(task);
        }
    }

    @Test
    @DisplayName("释放后可以再次抢到")
    void lockIsReacquirableAfterUnlock() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        JdbcTaskLock lock = new JdbcTaskLock(jdbc);
        String task = "itest-task-" + java.util.UUID.randomUUID();

        assertThat(lock.tryLock(task)).isTrue();
        lock.unlock(task);
        assertThat(lock.tryLock(task)).isTrue();
        lock.unlock(task);
    }
}
