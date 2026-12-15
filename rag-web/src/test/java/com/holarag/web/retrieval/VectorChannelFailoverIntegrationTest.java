package com.holarag.web.retrieval;

import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.retrieval.RetrievalMode;
import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.retrieval.RetrievalResult;
import com.holarag.core.vector.QdrantVectorIndex;
import com.holarag.core.vector.SimpleVectorChannel;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorPoint;

import com.holarag.web.embedding.HttpEmbeddingProvider;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 向量通道故障转移的端到端集成测试（真实本地 Ollama + 真实 Qdrant）。
 *
 * <p><b>验证的是「整条链」而不是单个类</b>：
 * <ol>
 *   <li>主通道（百炼）没有 api-key → 必然失败 → 自动切到本地 Ollama 备用通道；</li>
 *   <li>备用通道的向量真的写进了<b>它自己的</b> collection，并能被召回；</li>
 *   <li>切换被标注出来（{@code degraded=true} + {@code vectorSource=ollama}）——
 *       「主通道长期挂着、一直用备胎」必须看得见。</li>
 * </ol>
 *
 * <p>Ollama 或 Qdrant 不可用时用例跳过。
 */
class VectorChannelFailoverIntegrationTest {

    private static final String OLLAMA_BASE_URL = System.getenv().getOrDefault(
            "OLLAMA_BASE_URL", "http://127.0.0.1:11434/v1");
    private static final String OLLAMA_MODEL = System.getenv().getOrDefault(
            "OLLAMA_EMBEDDING_MODEL", "qwen3-embedding:0.6b");
    private static final String QDRANT_URL = System.getenv().getOrDefault(
            "QDRANT_REST_URL", "http://127.0.0.1:6333");
    private static final int DIMENSION = 1024;

    /** 独立集合，避免污染正式 collection。 */
    private final String collection = "hola_rag_failover_itest";

    @Test
    @DisplayName("主通道不可用时切到本地 Ollama，备用通道的向量能召回")
    void failoverToLocalOllamaAndRecall() {
        assumeTrue(ollamaAvailable(), "Ollama 不可用，跳过集成测试");
        assumeTrue(qdrantAvailable(), "Qdrant 不可用，跳过集成测试");

        VectorChannel dashscope = channel("dashscope",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "text-embedding-v3",
                QDRANT_URL, "hola_rag_chunk_itest", 1000);
        VectorChannel ollama = channel("ollama", OLLAMA_BASE_URL, OLLAMA_MODEL,
                QDRANT_URL, collection, 30_000);

        // 备用通道先写入一条真实向量（真实 Ollama + 真实 Qdrant）
        // Qdrant 的点 ID 必须是 UUID 或无符号整数；生产里的 chunk_id 正是 UUIDv5 派生
        String chunkId = UUID.randomUUID().toString();
        float[] vector = ollama.embed("向量通路容灾演练");
        ollama.index().upsertBatch(List.of(new VectorPoint(chunkId, "doc-itest", 1L, vector,
                "tenant-itest", "hr", List.of(), List.of())));

        RetrievalResult result = new RetrievalOrchestrator(List.of(dashscope, ollama),
                new EmptyKeywordIndex())
                .retrieve("向量通路容灾演练", 5, Map.of());

        // 切换发生且被标注
        assertThat(result.vectorSource()).isEqualTo("ollama");
        assertThat(result.degraded()).isTrue();
        // 关键词通路本身没报错（只是无命中）→ 仍是 BOTH；降级标记来自「用了备用通道」
        assertThat(result.mode()).isEqualTo(RetrievalMode.BOTH);
        // 备用通道写入的向量能被召回（证明向量 → collection → 召回整条链通）
        assertThat(result.chunks()).extracting(chunk -> chunk.chunkId()).contains(chunkId);
    }

    @Test
    @DisplayName("主通道无 api-key 时不发出请求，直接失败并切下一通道")
    void primaryWithoutApiKeyFailsFastWithoutRequest() {
        assumeTrue(ollamaAvailable(), "Ollama 不可用，跳过集成测试");
        assumeTrue(qdrantAvailable(), "Qdrant 不可用，跳过集成测试");

        VectorChannel dashscope = channel("dashscope",
                "https://dashscope.aliyuncs.com/compatible-mode/v1", "text-embedding-v3",
                QDRANT_URL, "hola_rag_chunk_itest", 1000);
        VectorChannel ollama = channel("ollama", OLLAMA_BASE_URL, OLLAMA_MODEL,
                QDRANT_URL, collection, 30_000);

        RetrievalResult result = new RetrievalOrchestrator(List.of(dashscope, ollama),
                new EmptyKeywordIndex())
                .retrieve("容灾演练", 5, Map.of());

        assertThat(result.vectorSource()).isEqualTo("ollama");
        assertThat(result.degraded()).isTrue();
    }

    private VectorChannel channel(String id, String baseUrl, String model,
                                  String qdrantUrl, String qdrantCollection, int timeoutMillis) {
        QdrantVectorIndex index = new QdrantVectorIndex(qdrantUrl, qdrantCollection,
                HttpClients.createDefault(), 2000, DIMENSION,
                CircuitBreakerRegistry.ofDefaults(), "qdrant");
        // 集合不存在才建（Qdrant 对已存在的集合返回 409）
        if (index.actualDimension() < 0) {
            index.ensureCollection(DIMENSION);
        }
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                baseUrl.endsWith("/embeddings") ? baseUrl : baseUrl + "/embeddings",
                model, DIMENSION, "", false,
                "embedding", "embedding",
                CircuitBreakerRegistry.ofDefaults(),
                RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()),
                HttpClients.createDefault(), timeoutMillis);
        return new SimpleVectorChannel(id, DIMENSION, provider, index);
    }

    private static boolean ollamaAvailable() {
        return reachable(OLLAMA_BASE_URL.replace("/v1", "") + "/api/tags");
    }

    private static boolean qdrantAvailable() {
        return reachable(QDRANT_URL + "/collections");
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

    /** 关键词通路替身：只关心向量通路。 */
    static final class EmptyKeywordIndex implements KeywordIndex {

        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            return List.of();
        }
    }
}
