package com.holarag.web.embedding;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;

import com.holarag.core.retrieval.RetrievalOrchestrator.QueryEmbeddingProvider;

import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 百炼（DashScope）Embedding 调用。
 *
 * <p><b>对接形态对齐 mcp-servers</b>：百炼 <b>compatible-mode</b>（OpenAI 兼容协议）
 * + {@code text-embedding-v3} + 1024 维 + {@code Authorization: Bearer {api-key}}。
 * 百炼的 compatible-mode 与 OpenAI 协议完全一致，因此**不需要引入 langchain4j 与
 * 阿里 DashScope SDK**（那会为一次 HTTP 调用拖进整套 SDK），直接按兼容协议调用即可。
 *
 * <p><b>服务不可用即抛异常</b>：由 {@code RetrievalOrchestrator} 捕获并降级为
 * 关键词通路，绝不编造向量。
 *
 * <p><b>没有 api-key 就不发请求</b>：无鉴权请求既会被服务端拒绝，
 * 也可能把查询词发到不该去的地方。
 */
public class HttpEmbeddingProvider implements QueryEmbeddingProvider {

    private static final Logger log = LoggerFactory.getLogger(HttpEmbeddingProvider.class);

    /** 单次调用超时（连接 + 读响应）。 */
    public static final int DEFAULT_TIMEOUT_MILLIS = 150;

    private final String endpoint;
    private final String model;
    private final int dimension;
    private final String apiKey;
    private final CloseableHttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int timeoutMillis;

    public HttpEmbeddingProvider(String endpoint, String model, int dimension, String apiKey) {
        this(endpoint, model, dimension, apiKey, HttpClients.createDefault(), DEFAULT_TIMEOUT_MILLIS);
    }

    public HttpEmbeddingProvider(String endpoint, String model, int dimension, String apiKey,
                                  CloseableHttpClient httpClient, int timeoutMillis) {
        this.endpoint = endpoint;
        this.model = model;
        this.dimension = dimension;
        this.apiKey = apiKey;
        this.httpClient = httpClient;
        this.timeoutMillis = timeoutMillis;
    }

    @Override
    @CircuitBreaker(name = "embedding")
    @Retry(name = "embedding")
    public float[] embed(String query) {
        if (endpoint == null || endpoint.isBlank()) {
            // 未配置 Embedding 服务：直接失败 → 向量通路降级，不编造向量
            throw new EmbeddingException("未配置 Embedding 服务地址");
        }
        if (apiKey == null || apiKey.isBlank()) {
            // 无凭证不发起请求：无鉴权请求既会被拒绝，也可能把查询词发到不该去的地方
            throw new EmbeddingException("未配置百炼 api-key");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("input", query);
        body.put("model", model);
        body.put("dimensions", dimension);

        HttpPost request = new HttpPost(endpoint);
        // 超时在<b>传输层</b>生效：resilience4j 2.x 的 @TimeLimiter 只支持 CompletionStage
        // 返回类型，同步方法用不了；在 socket 层掐断才能真正打断阻塞读
        request.setConfig(RequestConfig.custom()
                .setConnectTimeout(timeoutMillis)
                .setSocketTimeout(timeoutMillis)
                .setConnectionRequestTimeout(timeoutMillis)
                .build());
        request.setHeader("Authorization", "Bearer " + apiKey);
        request.setEntity(new StringEntity(toJson(body), ContentType.APPLICATION_JSON));
        try (CloseableHttpResponse response = httpClient.execute(request)) {
            int status = response.getStatusLine().getStatusCode();
            String content = "";
            if (response.getEntity() != null) {
                try (java.io.InputStream stream = response.getEntity().getContent()) {
                    content = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            if (status >= 400) {
                // 带上百炼返回的原因：区分「api-key 失效/被封禁」「限流」「欠费」
                // ——它们的处置完全不同，只报 HTTP 状态码会让人无从下手
                throw new EmbeddingException("Embedding 服务返回 HTTP " + status
                        + "：" + brief(content));
            }
            return parseVector(content);
        } catch (IOException e) {
            throw new EmbeddingException("Embedding 服务调用失败: " + e.getMessage(), e);
        }
    }

    private float[] parseVector(String content) {
        try {
            Map<String, Object> parsed = objectMapper.readValue(content, new TypeReference<>() {
            });
            Object data = parsed.get("data");
            if (data instanceof List<?> items && !items.isEmpty() && items.get(0) instanceof Map<?, ?> first) {
                Object embedding = first.get("embedding");
                if (embedding instanceof List<?> vector) {
                    float[] result = new float[vector.size()];
                    for (int i = 0; i < vector.size(); i++) {
                        result[i] = vector.get(i) instanceof Number number ? number.floatValue() : 0f;
                    }
                    return result;
                }
            }
            throw new EmbeddingException("Embedding 服务响应中缺少向量");
        } catch (IOException e) {
            throw new EmbeddingException("Embedding 服务响应解析失败", e);
        }
    }

    /**
     * 截取服务端错误原因（只取前 200 字符，避免把整段响应塞进日志）。
     */
    private static String brief(String content) {
        if (content == null || content.isBlank()) {
            return "(无响应体)";
        }
        String trimmed = content.trim();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "…";
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new EmbeddingException("Embedding 请求序列化失败", e);
        }
    }
}
