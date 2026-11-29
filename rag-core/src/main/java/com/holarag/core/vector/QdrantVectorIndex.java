package com.holarag.core.vector;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Qdrant 稠密向量索引适配器（REST API）。
 *
 * <p><b>为何走 REST 而非官方 gRPC 客户端</b>：官方客户端会引入 gRPC + protobuf + netty
 * 全家桶（约 20MB 传递依赖），而这里只用到四个稳定端点；REST 方案还能用本地 HTTP 夹具
 * 完整单测（design D1）。替换实现不影响调用方——{@link VectorIndex} 接口不变。
 *
 * <p><b>过滤语义是本类最要紧的地方</b>：数组字段必须译成 {@code match.any}（任一命中），
 * 绝不能是 {@code match.all}（AND）——AND 语义会让无权分片进入候选池并挤占名额，
 * 表现为召回率断崖下跌而非报错。
 */
public class QdrantVectorIndex implements VectorIndex {

    private static final Logger log = LoggerFactory.getLogger(QdrantVectorIndex.class);

    private final String baseUrl;
    private final String collection;
    private final CloseableHttpClient httpClient;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final int timeoutMillis;
    private final VectorValidator vectorValidator = new VectorValidator();
    private final int dimension;

    /** 单次调用超时（连接 + 读响应）。 */
    public static final int DEFAULT_TIMEOUT_MILLIS = 100;

    public QdrantVectorIndex(String baseUrl, String collection) {
        this(baseUrl, collection, HttpClients.createDefault(), DEFAULT_TIMEOUT_MILLIS, 0);
    }

    public QdrantVectorIndex(String baseUrl, String collection, CloseableHttpClient httpClient,
                              int timeoutMillis, int dimension) {
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.collection = collection;
        this.httpClient = httpClient;
        this.timeoutMillis = timeoutMillis;
        this.dimension = dimension;
    }

    @Override
    @CircuitBreaker(name = "qdrant")
    public List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter) {
        // 查询向量同样受校验：非法向量会让余弦相似度变成 NaN，召回结果静默失真
        String invalid = vectorValidator.validate(vector, dimension);
        if (invalid != null) {
            throw new VectorIndexException("查询向量校验不通过: " + invalid);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("vector", vector);
        body.put("limit", topK);
        body.put("with_payload", true);
        Map<String, Object> translated = translateFilter(filter);
        if (!translated.isEmpty()) {
            body.put("filter", translated);
        }

        String response = post("/collections/" + collection + "/points/search", toJson(body));
        List<VectorHit> hits = new ArrayList<>();
        try {
            Map<String, Object> parsed = objectMapper.readValue(response, new TypeReference<>() {
            });
            Object result = parsed.get("result");
            if (!(result instanceof List<?> items)) {
                return hits;
            }
            for (Object item : items) {
                if (item instanceof Map<?, ?> point) {
                    String id = String.valueOf(point.get("id"));
                    Object score = point.get("score");
                    hits.add(new VectorHit(id,
                            score instanceof Number number ? number.floatValue() : 0f));
                }
            }
        } catch (IOException e) {
            throw new VectorIndexException("向量召回响应解析失败", e);
        }
        return hits;
    }

    @Override
    @CircuitBreaker(name = "qdrant")
    public void upsertBatch(List<VectorPoint> points) {
        if (points == null || points.isEmpty()) {
            return;
        }
        List<Map<String, Object>> payload = new ArrayList<>(points.size());
        for (VectorPoint point : points) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", point.chunkId());
            item.put("vector", point.vector());
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("chunk_id", point.chunkId());
            fields.put("doc_id", point.docId());
            fields.put("version", point.version());
            fields.put("tenant_id", point.tenantId());
            fields.put("biz_domain", point.bizDomain());
            fields.put("permission_tag", point.permissionTags());
            fields.put("acl_group", point.aclGroups());
            item.put("payload", fields);
            payload.add(item);
        }
        put("/collections/" + collection + "/points?wait=true",
                toJson(Map.of("points", payload)));
        log.info("[Qdrant] 分片向量写入完成 count={} collection={}", points.size(), collection);
    }

    @Override
    @CircuitBreaker(name = "qdrant")
    public void deleteByIds(List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return;
        }
        post("/collections/" + collection + "/points/delete",
                toJson(Map.of("points", chunkIds)));
        log.info("[Qdrant] 分片向量删除完成 count={} collection={}", chunkIds.size(), collection);
    }

    /**
     * 创建集合（维度固定，重复创建视为已存在）。
     *
     * @param dimension 向量维度
     */
    public void ensureCollection(int dimension) {
        Map<String, Object> body = Map.of(
                "vectors", Map.of("size", dimension, "distance", "Cosine"));
        put("/collections/" + collection, toJson(body));
    }

    /**
     * 过滤条件翻译：单值 → {@code match.value}，数组 → {@code match.any}（任一命中）。
     *
     * <p><b>空集合不产出条件</b>：空数组表达的是「无限制」，会让无权分片进入候选池；
     * 该场景由回表校验兜底剔除。
     */
    static Map<String, Object> translateFilter(Map<String, Object> filter) {
        List<Map<String, Object>> must = new ArrayList<>();
        if (filter == null) {
            return Map.of();
        }
        filter.forEach((field, value) -> {
            if (value == null) {
                return;
            }
            if (value instanceof Collection<?> collection) {
                List<String> values = collection.stream()
                        .filter(Objects::nonNull)
                        .map(String::valueOf)
                        .toList();
                if (values.isEmpty()) {
                    return;
                }
                must.add(Map.of("key", field, "match", Map.of("any", values)));
            } else {
                must.add(Map.of("key", field, "match", Map.of("value", String.valueOf(value))));
            }
        });
        return must.isEmpty() ? Map.of() : Map.of("must", must);
    }

    private String post(String path, String body) {
        HttpPost request = new HttpPost(baseUrl + path);
        request.setConfig(timeoutConfig());
        request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
        return execute(request);
    }

    private String put(String path, String body) {
        HttpPut request = new HttpPut(baseUrl + path);
        request.setConfig(timeoutConfig());
        request.setEntity(new StringEntity(body, ContentType.APPLICATION_JSON));
        return execute(request);
    }

    /**
     * 传输层超时：真正打断阻塞读，而不是等对端自己超时。
     */
    private RequestConfig timeoutConfig() {
        return RequestConfig.custom()
                .setConnectTimeout(timeoutMillis)
                .setSocketTimeout(timeoutMillis)
                .setConnectionRequestTimeout(timeoutMillis)
                .build();
    }

    private String execute(org.apache.http.client.methods.HttpUriRequest request) {
        try (CloseableHttpResponse response = httpClient.execute(request)) {
            int status = response.getStatusLine().getStatusCode();
            String body = "";
            if (response.getEntity() != null) {
                try (java.io.InputStream content = response.getEntity().getContent()) {
                    body = new String(content.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
            if (status >= 400) {
                throw new VectorIndexException("Qdrant 请求失败: HTTP " + status + " " + body);
            }
            return body;
        } catch (IOException e) {
            throw new VectorIndexException("Qdrant 请求异常: " + e.getMessage(), e);
        }
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (IOException e) {
            throw new VectorIndexException("Qdrant 请求体序列化失败", e);
        }
    }
}
