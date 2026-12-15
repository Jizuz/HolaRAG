package com.holarag.web.ingest;

import com.holarag.core.chunk.JdbcChunkIndexSource;
import com.holarag.core.vector.QdrantVectorIndex;
import com.holarag.core.vector.SimpleVectorChannel;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorIndexRebuilder;
import com.holarag.core.vector.VectorValidator;

import com.holarag.web.embedding.HttpEmbeddingProvider;
import com.holarag.web.lock.JdbcTaskLock;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 通道级回填的端到端集成测试（真实 MySQL + 真实 Qdrant + 真实本地 Ollama）。
 *
 * <p><b>验证的是「备用索引能不能被填满」这件事</b>：
 * 空备份索引上的故障转移只会返回 0 条，比不做容灾更糟。
 * 所以回填必须能从权威源（MySQL {@code doc_chunk}）把分片补进备用 collection。
 *
 * <p>用独立的通道标识与独立的 collection，不污染正式索引。
 */
class VectorChannelBackfillIntegrationTest {

    private static final String MYSQL_URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String MYSQL_USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String MYSQL_PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");
    private static final String OLLAMA_BASE_URL = System.getenv().getOrDefault(
            "OLLAMA_BASE_URL", "http://127.0.0.1:11434/v1");
    private static final String OLLAMA_MODEL = System.getenv().getOrDefault(
            "OLLAMA_EMBEDDING_MODEL", "qwen3-embedding:0.6b");
    private static final String QDRANT_URL = System.getenv().getOrDefault(
            "QDRANT_REST_URL", "http://127.0.0.1:6333");
    private static final int DIMENSION = 1024;

    /** 测试专用通道标识与 collection：不碰正式索引。 */
    private static final String CHANNEL_ID = "ollama-itest";
    private static final String COLLECTION = "hola_rag_backfill_itest";

    private static JdbcTemplate jdbc;
    private static boolean mysqlAvailable;

    @BeforeAll
    static void setUpDatabase() {
        try {
            DriverManagerDataSource dataSource =
                    new DriverManagerDataSource(MYSQL_URL, MYSQL_USER, MYSQL_PASSWORD);
            jdbc = new JdbcTemplate(dataSource);
            jdbc.queryForObject("SELECT 1", Integer.class);
            mysqlAvailable = true;
        } catch (RuntimeException e) {
            mysqlAvailable = false;
        }
    }

    @AfterAll
    static void cleanUp() {
        if (jdbc != null) {
            try {
                jdbc.update("DELETE FROM chunk_vector_state WHERE channel_id = ?", CHANNEL_ID);
            } catch (RuntimeException e) {
                // 清理失败不影响结论
            }
        }
    }

    @Test
    @DisplayName("回填把权威源的分片补进备用 collection，并记录通道级写入状态")
    void backfillFillsBackupCollectionFromAuthoritativeSource() {
        assumeTrue(mysqlAvailable, "MySQL 不可用，跳过集成测试");
        assumeTrue(qdrantAvailable(), "Qdrant 不可用，跳过集成测试");
        assumeTrue(ollamaAvailable(), "Ollama 不可用，跳过集成测试");

        VectorChannelStateRepository state = new VectorChannelStateRepository(jdbc);
        JdbcChunkIndexSource source = new JdbcChunkIndexSource(jdbc);
        VectorChannel channel = ollamaChannel();

        // 清掉本测试通道的历史状态 → 制造缺口
        jdbc.update("DELETE FROM chunk_vector_state WHERE channel_id = ?", CHANNEL_ID);
        Integer active = jdbc.queryForObject(
                "SELECT COUNT(1) FROM doc_chunk WHERE status = 'ACTIVE'", Integer.class);
        assumeTrue(active != null && active > 0, "权威源没有生效分片，跳过集成测试");

        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), state);
        int written = rebuilder.backfillMissing(200);

        assertThat(written).isEqualTo(active);
        // 通道级写入状态已记录（缺口表被填平）
        assertThat(state.countIndexed(CHANNEL_ID)).isEqualTo(active.longValue());
        // 缺口已被消费：再查一次应为空
        assertThat(state.listMissingChunkIds(CHANNEL_ID, 10)).isEmpty();
    }

    @Test
    @DisplayName("回填任务经互斥锁后仍能正常补齐缺口")
    void backfillTaskFillsGapThroughTaskLock() {
        assumeTrue(mysqlAvailable, "MySQL 不可用，跳过集成测试");
        assumeTrue(qdrantAvailable(), "Qdrant 不可用，跳过集成测试");
        assumeTrue(ollamaAvailable(), "Ollama 不可用，跳过集成测试");

        VectorChannelStateRepository state = new VectorChannelStateRepository(jdbc);
        JdbcChunkIndexSource source = new JdbcChunkIndexSource(jdbc);
        VectorChannel channel = ollamaChannel();
        jdbc.update("DELETE FROM chunk_vector_state WHERE channel_id = ?", CHANNEL_ID);

        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), state);
        VectorChannelBackfillTask task = new VectorChannelBackfillTask(
                new com.holarag.core.vector.VectorIndexRebuilders(List.of(rebuilder)),
                new JdbcTaskLock(jdbc), 200);

        task.run();

        assertThat(state.countIndexed(CHANNEL_ID)).isPositive();
    }

    private VectorChannel ollamaChannel() {
        QdrantVectorIndex index = new QdrantVectorIndex(QDRANT_URL, COLLECTION,
                HttpClients.createDefault(), 2000, DIMENSION,
                CircuitBreakerRegistry.ofDefaults(), "qdrant");
        if (index.actualDimension() < 0) {
            index.ensureCollection(DIMENSION);
        }
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                OLLAMA_BASE_URL.endsWith("/embeddings") ? OLLAMA_BASE_URL : OLLAMA_BASE_URL + "/embeddings",
                OLLAMA_MODEL, DIMENSION, "", false,
                "embeddingOllama", "embeddingOllama",
                CircuitBreakerRegistry.ofDefaults(),
                RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()),
                HttpClients.createDefault(), 30_000);
        return new SimpleVectorChannel(CHANNEL_ID, DIMENSION, provider, index);
    }

    private static boolean qdrantAvailable() {
        return reachable(QDRANT_URL + "/collections");
    }

    private static boolean ollamaAvailable() {
        return reachable(OLLAMA_BASE_URL.replace("/v1", "") + "/api/tags");
    }

    private static boolean reachable(String url) {
        try {
            HttpURLConnection connection =
                    (HttpURLConnection) URI.create(url).toURL().openConnection();
            connection.setConnectTimeout(1000);
            connection.setReadTimeout(2000);
            int status = connection.getResponseCode();
            connection.disconnect();
            return status == 200;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
