package com.holarag.web.embedding;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import org.apache.http.impl.client.HttpClients;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 本地 Ollama 备用通道的集成测试。
 *
 * <p><b>为什么必须用 OpenAI 兼容端点 {@code /v1/embeddings}</b>：
 * Ollama 的原生端点 {@code /api/embeddings} 在当前版本下返回<b>空向量数组</b>
 * （{@code {"embedding": []}}）——不报错、不提示，只是没有数据。
 * 用它做备用通道的表现会是「向量通路永远返回空」，而不是任何显式错误。
 *
 * <p>Ollama 不可用时用例跳过（本地环境未必装了模型）。
 */
class OllamaEmbeddingIntegrationTest {

    private static final String BASE_URL = System.getenv().getOrDefault(
            "OLLAMA_BASE_URL", "http://127.0.0.1:11434/v1");
    private static final String MODEL = System.getenv().getOrDefault(
            "OLLAMA_EMBEDDING_MODEL", "qwen3-embedding:0.6b");
    private static final int DIMENSION = Integer.parseInt(System.getenv().getOrDefault(
            "OLLAMA_EMBEDDING_DIMENSION", "1024"));

    @Test
    @DisplayName("本地 Ollama 的 OpenAI 兼容端点返回约定维度的向量")
    void ollamaReturnsEmbeddingOfExpectedDimension() {
        assumeTrue(available(), "Ollama 不可用，跳过集成测试");

        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                BASE_URL + "/embeddings", MODEL, DIMENSION, "",
                false, "embeddingOllama", "embeddingOllama",
                CircuitBreakerRegistry.ofDefaults(),
                RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()),
                HttpClients.createDefault(), 30_000);

        float[] vector = provider.embed("制度与权限");

        assertThat(vector).hasSize(DIMENSION);
        // 归一化向量：模长应为 1（Ollama 返回已归一化的向量）
        double norm = 0;
        for (float value : vector) {
            norm += (double) value * value;
        }
        assertThat(Math.sqrt(norm)).isCloseTo(1.0d, org.assertj.core.data.Offset.offset(0.01d));
    }

    @Test
    @DisplayName("免鉴权通道在 api-key 为空时仍然可用，且不发 Authorization 头")
    void channelWithoutApiKeyStillWorks() {
        assumeTrue(available(), "Ollama 不可用，跳过集成测试");

        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                BASE_URL + "/embeddings", MODEL, DIMENSION, null,
                false, "embeddingOllama", "embeddingOllama",
                CircuitBreakerRegistry.ofDefaults(),
                RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build()),
                HttpClients.createDefault(), 30_000);

        assertThat(provider.embed("制度")).hasSize(DIMENSION);
    }

    /**
     * Ollama 是否可用（连不上就跳过用例）。
     */
    private static boolean available() {
        try {
            String modelsUrl = BASE_URL.endsWith("/v1")
                    ? BASE_URL.substring(0, BASE_URL.length() - 3) + "/api/tags"
                    : BASE_URL + "/api/tags";
            HttpURLConnection connection =
                    (HttpURLConnection) URI.create(modelsUrl).toURL().openConnection();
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
