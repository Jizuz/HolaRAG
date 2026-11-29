package com.holarag.core.vector;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Qdrant 向量索引适配器测试（TDD 红阶段，任务 1.1）。
 *
 * <p>用 JDK 内置 HTTP 服务器当 Qdrant 夹具——本机 Qdrant 不可达，
 * 但适配器的<b>请求体构造与响应解析</b>恰恰是最容易出错、也最该被测住的部分。
 *
 * <p>重点断言<b>过滤语义</b>：数组字段必须译成 {@code any}（任一命中），
 * 绝不能是 {@code all}——AND 语义会让无权分片进候选池并挤占名额，
 * 表现为召回率断崖下跌而非报错。
 */
class QdrantVectorIndexTest {

    private HttpServer server;
    private String baseUrl;
    private final List<String> requestPaths = new ArrayList<>();
    private final List<String> requestBodies = new ArrayList<>();
    private String responseBody = "{\"result\":[]}";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            requestPaths.add(exchange.getRequestURI().getPath());
            requestBodies.add(read(exchange.getRequestBody()));
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("写入请求体携带分片标识、版本与权限字段")
    void upsertCarriesMetadataAndPayload() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");
        VectorPoint point = new VectorPoint("chunk-1", "doc-1", 3L,
                new float[]{0.1f, 0.2f}, "tenant-1", "hr",
                List.of("tag-a"), List.of("group-a"));

        index.upsertBatch(List.of(point));

        assertThat(requestPaths).containsExactly("/collections/test_collection/points");
        String body = requestBodies.get(0);
        assertThat(body).contains("\"chunk_id\":\"chunk-1\"")
                .contains("\"doc_id\":\"doc-1\"")
                .contains("\"version\":3")
                .contains("\"tenant_id\":\"tenant-1\"")
                .contains("\"biz_domain\":\"hr\"")
                .contains("\"permission_tag\":[\"tag-a\"]")
                .contains("\"acl_group\":[\"group-a\"]")
                .contains("\"vector\":[0.1,0.2]");
    }

    @Test
    @DisplayName("过滤条件翻译为 Qdrant 结构：单值用 match.value，数组用 match.any")
    void filterIsTranslatedToQdrantStructure() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");

        index.query(new float[]{0.1f}, 5, Map.of(
                "tenant_id", "tenant-1",
                "permission_tag", List.of("tag-a", "tag-b")));

        String body = requestBodies.get(0);
        assertThat(body).contains("\"key\":\"tenant_id\"")
                .contains("\"value\":\"tenant-1\"")
                .contains("\"key\":\"permission_tag\"")
                .contains("\"any\":[\"tag-a\",\"tag-b\"]");
        // 数组字段绝不能译成 all（AND 语义）
        assertThat(body).doesNotContain("\"all\"");
    }

    @Test
    @DisplayName("空集合不产出该过滤条件——交由回表校验兜底")
    void emptyCollectionProducesNoFilter() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");

        index.query(new float[]{0.1f}, 5, Map.of("permission_tag", List.of()));

        String body = requestBodies.get(0);
        assertThat(body).doesNotContain("permission_tag");
    }

    @Test
    @DisplayName("查询向量非法时拒绝召回——不让 NaN 向量静默毁掉召回")
    void invalidQueryVectorIsRejected() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection",
                org.apache.http.impl.client.HttpClients.createDefault(), 1000, 3);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> index.query(new float[]{Float.NaN, 0.2f}, 5, Map.of()))
                .isInstanceOf(VectorIndexException.class)
                .hasMessageContaining("校验不通过");
    }

    @Test
    @DisplayName("召回结果按相似度解析出分片标识与分值")
    void searchResponseIsParsed() {
        responseBody = """
                {"result":[
                  {"id":"chunk-1","score":0.91,"payload":{"chunk_id":"chunk-1"}},
                  {"id":"chunk-2","score":0.42,"payload":{"chunk_id":"chunk-2"}}
                ]}
                """;
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");

        List<VectorHit> hits = index.query(new float[]{0.1f}, 10, Map.of());

        assertThat(hits).hasSize(2);
        assertThat(hits.get(0).chunkId()).isEqualTo("chunk-1");
        assertThat(hits.get(0).score()).isEqualTo(0.91f, org.assertj.core.data.Offset.offset(0.001f));
        assertThat(hits.get(1).chunkId()).isEqualTo("chunk-2");
    }

    @Test
    @DisplayName("删除请求体携带分片标识列表")
    void deleteCarriesChunkIds() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");

        index.deleteByIds(List.of("chunk-1", "chunk-2"));

        assertThat(requestPaths).containsExactly("/collections/test_collection/points/delete");
        assertThat(requestBodies.get(0)).contains("\"chunk-1\"").contains("\"chunk-2\"");
    }

    @Test
    @DisplayName("集合创建带上向量维度与距离度量")
    void ensureCollectionCarriesDimension() {
        QdrantVectorIndex index = new QdrantVectorIndex(baseUrl, "test_collection");

        index.ensureCollection(1024);

        assertThat(requestPaths).containsExactly("/collections/test_collection");
        assertThat(requestBodies.get(0)).contains("\"size\":1024").contains("Cosine");
    }

    private static String read(InputStream input) {
        try {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
