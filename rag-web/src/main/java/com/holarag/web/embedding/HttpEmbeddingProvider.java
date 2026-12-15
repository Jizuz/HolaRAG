package com.holarag.web.embedding;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;

import com.holarag.core.vector.VectorEmbedder;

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
 * OpenAI 兼容协议的 Embedding 调用。
 *
 * <p><b>对接形态</b>：{@code base-url + /embeddings} + {@code model} +
 * {@code Authorization: Bearer {api-key}}。百炼 compatible-mode 与本地 Ollama
 * 的 {@code /v1/embeddings} 都是这个协议，因此<b>同一份实现</b>可以同时对接云端与本地模型。
 *
 * <p><b>服务不可用即抛异常</b>：由向量通道的编排逻辑捕获并切换到下一个通道，
 * 绝不编造向量。
 *
 * <p><b>没有 api-key 就不发请求</b>——但仅对<b>要求鉴权</b>的通道成立：
 * 本地 Ollama 没有鉴权概念，空 key 时直接不发 {@code Authorization} 头即可。
 */
public class HttpEmbeddingProvider implements VectorEmbedder {

    private static final Logger log = LoggerFactory.getLogger(HttpEmbeddingProvider.class);

    /** 单次调用超时（连接 + 读响应）。 */
    public static final int DEFAULT_TIMEOUT_MILLIS = 150;

    /** 默认熔断实例名（云端主通道沿用既有实例名，仪表盘与告警规则不用改）。 */
    public static final String DEFAULT_CIRCUIT_BREAKER = "embedding";

    /** 默认重试实例名。 */
    public static final String DEFAULT_RETRY = "embedding";

    private final String endpoint;
    private final String model;
    private final int dimension;
    private final String apiKey;
    private final boolean requireApiKey;
    private final CloseableHttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int timeoutMillis;
    private final CircuitBreakerRegistry circuitBreakers;
    private final RetryRegistry retries;
    private final String circuitBreakerName;
    private final String retryName;

    public HttpEmbeddingProvider(String endpoint, String model, int dimension, String apiKey) {
        this(endpoint, model, dimension, apiKey, true, DEFAULT_CIRCUIT_BREAKER, DEFAULT_RETRY,
                CircuitBreakerRegistry.ofDefaults(), noRetryRegistry(),
                HttpClients.createDefault(), DEFAULT_TIMEOUT_MILLIS);
    }

    public HttpEmbeddingProvider(String endpoint, String model, int dimension, String apiKey,
                                  CloseableHttpClient httpClient, int timeoutMillis) {
        this(endpoint, model, dimension, apiKey, true, DEFAULT_CIRCUIT_BREAKER, DEFAULT_RETRY,
                CircuitBreakerRegistry.ofDefaults(), noRetryRegistry(),
                httpClient, timeoutMillis);
    }

    /**
     * 不含 Spring 时的默认注册表：<b>不重试</b>。
     *
     * <p>生产环境的实例来自 Spring 自动装配的 {@code RetryRegistry}
     * （由 {@code application.yml} 的 {@code resilience4j.retry.instances.*} 配置）；
     * 这里的默认只是让单元测试不依赖 Spring 上下文，且行为与改造前一致（单次调用）。
     */
    private static RetryRegistry noRetryRegistry() {
        return RetryRegistry.of(RetryConfig.custom().maxAttempts(1).build());
    }

    /**
     * 完整装配（按通道独立配置容错实例与超时）。
     *
     * @param endpoint            Embedding 端点（base-url + /embeddings）
     * @param model               模型标识
     * @param dimension           向量维度
     * @param apiKey              凭证（{@code requireApiKey=false} 时可为空）
     * @param requireApiKey       是否要求凭证；为 true 时无凭证<b>不发请求</b>
     * @param circuitBreakerName  熔断实例名（每个通道一个，互不影响）
     * @param retryName           重试实例名
     * @param circuitBreakers     熔断实例注册表
     * @param retries             重试实例注册表
     * @param httpClient          HTTP 客户端
     * @param timeoutMillis       单次调用超时（毫秒）
     */
    public HttpEmbeddingProvider(String endpoint, String model, int dimension, String apiKey,
                                  boolean requireApiKey,
                                  String circuitBreakerName, String retryName,
                                  CircuitBreakerRegistry circuitBreakers, RetryRegistry retries,
                                  CloseableHttpClient httpClient, int timeoutMillis) {
        this.endpoint = endpoint;
        this.model = model;
        this.dimension = dimension;
        this.apiKey = apiKey;
        this.requireApiKey = requireApiKey;
        this.circuitBreakerName = circuitBreakerName == null || circuitBreakerName.isBlank()
                ? DEFAULT_CIRCUIT_BREAKER : circuitBreakerName;
        this.retryName = retryName == null || retryName.isBlank() ? DEFAULT_RETRY : retryName;
        this.circuitBreakers = circuitBreakers;
        this.retries = retries;
        this.httpClient = httpClient;
        this.timeoutMillis = timeoutMillis;
    }

    @Override
    public float[] embed(String query) {
        // 熔断在外、重试在内：熔断器看到的是「一次逻辑调用」的最终结果，
        // 而不是单次尝试——与注解方案的嵌套顺序一致（application.yml 的 aspect 顺序注释）。
        CircuitBreaker breaker = circuitBreakers.circuitBreaker(circuitBreakerName);
        return retries.retry(retryName)
                .executeSupplier(() -> breaker.executeSupplier(() -> doEmbed(query)));
    }

    private float[] doEmbed(String query) {
        if (endpoint == null || endpoint.isBlank()) {
            // 未配置 Embedding 服务：直接失败 → 向量通路降级，不编造向量
            throw new EmbeddingException("未配置 Embedding 服务地址");
        }
        if (requireApiKey && (apiKey == null || apiKey.isBlank())) {
            // 无凭证不发起请求：无鉴权请求既会被拒绝，也可能把查询词发到不该去的地方
            throw new EmbeddingException("未配置 Embedding api-key");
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
        if (apiKey != null && !apiKey.isBlank()) {
            request.setHeader("Authorization", "Bearer " + apiKey);
        }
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
                // 带上服务端返回的原因：区分「api-key 失效/被封禁」「限流」「欠费」
                // ——它们的处置完全不同，只报 HTTP 状态码会让人无从下手
                throw new EmbeddingException("Embedding 服务返回 HTTP " + status
                        + "：" + brief(content));
            }
            return parseVector(content);
        } catch (IOException e) {
            // 传输层失败可重试：用专门类型表达，重试配置指向它即可
            throw new EmbeddingTransportException("Embedding 服务调用失败: " + e.getMessage(), e);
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
