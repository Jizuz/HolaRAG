package com.holarag.core.chunk;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 分片回表「批量」场景的集成测试。
 *
 * <p><b>为什么必须覆盖多标识</b>：回表按 {@code chunk_id IN (...)} 批量查，
 * 单标识时恰好不报错，<b>多标识才炸</b>——而检索一次召回 N 条是常态。
 * 单条测试永远测不出这类 bug，线上表现为「召回超过一条就 500」。
 */
class JdbcChunkRepositoryMultiIdIntegrationTest {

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
    @DisplayName("多个分片标识一次回表，条数与请求数一致")
    void multipleChunkIdsAreFetchedInOneStatement() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        List<String> ids = jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE status = 'ACTIVE' LIMIT 3", String.class);
        assumeTrue(ids.size() >= 2, "生效分片不足 2 个，跳过集成测试");

        JdbcChunkRepository repository = new JdbcChunkRepository(jdbc);
        List<ChunkRecord> records = repository.findByIds(ids);

        assertThat(records).hasSize(ids.size());
        assertThat(records).extracting(ChunkRecord::chunkId)
                .containsExactlyInAnyOrderElementsOf(ids);
    }

    @Test
    @DisplayName("权威源分片按标识批量读取（回填用）")
    void activeChunksAreFetchedByIds() {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        List<String> ids = jdbc.queryForList(
                "SELECT chunk_id FROM doc_chunk WHERE status = 'ACTIVE' LIMIT 3", String.class);
        assumeTrue(ids.size() >= 2, "生效分片不足 2 个，跳过集成测试");

        JdbcChunkIndexSource source = new JdbcChunkIndexSource(jdbc);
        List<IndexableChunk> chunks = source.loadChunksByIds(ids);

        assertThat(chunks).hasSize(ids.size());
        assertThat(chunks).extracting(IndexableChunk::chunkId)
                .containsExactlyInAnyOrderElementsOf(ids);
    }
}
