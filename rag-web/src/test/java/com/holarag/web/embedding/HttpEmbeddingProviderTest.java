package com.holarag.web.embedding;

import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 百炼（DashScope）Embedding 调用测试（TDD 红阶段）。
 *
 * <p>对接形态对齐 mcp-servers：百炼 <b>compatible-mode</b>（OpenAI 兼容协议）
 * + {@code text-embedding-v3} + 1024 维 + Bearer 鉴权。
 *
 * <p><b>没有 api-key 就不该发出请求</b>：无鉴权请求既会被服务端拒绝，
 * 也可能把查询词发到不该去的地方。
 */
class HttpEmbeddingProviderTest {

    private HttpServer server;
    private String endpoint;
    private final List<String> requestHeaders = new ArrayList<>();
    private final List<String> requestBodies = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/embeddings", exchange -> {
            requestHeaders.add(String.valueOf(exchange.getRequestHeaders().getFirst("Authorization")));
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(),
                    StandardCharsets.UTF_8));
            byte[] body = ("{\"object\":\"list\",\"data\":[{\"object\":\"embedding\","
                    + "\"embedding\":[0.1,0.2,0.3],\"index\":0}],"
                    + "\"model\":\"text-embedding-v3\","
                    + "\"usage\":{\"total_tokens\":8}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        server.start();
        endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/embeddings";
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("请求携带 Bearer 鉴权头")
    void requestCarriesBearerToken() {
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                endpoint, "text-embedding-v3", 1024, "sk-test-key");

        provider.embed("制度");

        assertThat(requestHeaders).containsExactly("Bearer sk-test-key");
    }

    @Test
    @DisplayName("请求体包含模型、输入与维度")
    void requestBodyCarriesModelInputAndDimensions() {
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                endpoint, "text-embedding-v3", 1024, "sk-test-key");

        provider.embed("制度");

        assertThat(requestBodies.get(0))
                .contains("\"model\":\"text-embedding-v3\"")
                .contains("\"input\":\"制度\"")
                .contains("\"dimensions\":1024");
    }

    @Test
    @DisplayName("正常调用解析出向量")
    void vectorIsParsed() {
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                endpoint, "text-embedding-v3", 3, "sk-test-key");

        float[] vector = provider.embed("制度");

        assertThat(vector).hasSize(3);
        assertThat(vector[0]).isCloseTo(0.1f, org.assertj.core.data.Offset.offset(0.001f));
    }

    @Test
    @DisplayName("未配置 api-key 时不发出请求")
    void missingApiKeyFailsBeforeRequest() {
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                endpoint, "text-embedding-v3", 1024, "  ");

        assertThatThrownBy(() -> provider.embed("制度"))
                .isInstanceOf(EmbeddingException.class);
        assertThat(requestHeaders).isEmpty();
    }

    @Test
    @DisplayName("服务返回错误时，异常里带上百炼给出的原因")
    void errorReasonIsCarriedInException() throws IOException {
        HttpServer failing = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        failing.createContext("/embeddings", exchange -> {
            byte[] body = ("{\"error\":{\"message\":\"API-key is blocked.\","
                    + "\"code\":\"InvalidApiKey\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(401, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        failing.start();
        try {
            HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                    "http://127.0.0.1:" + failing.getAddress().getPort() + "/embeddings",
                    "text-embedding-v3", 1024, "sk-test-key");

            assertThatThrownBy(() -> provider.embed("制度"))
                    .isInstanceOf(EmbeddingException.class)
                    .hasMessageContaining("401")
                    .hasMessageContaining("API-key is blocked");
        } finally {
            failing.stop(0);
        }
    }

    @Test
    @DisplayName("服务超时在传输层被掐断——不会一直等到对端放弃")
    void slowServiceIsCutOffByTransportTimeout() throws IOException {
        HttpServer slow = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        slow.createContext("/embeddings", exchange -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"data\":[{\"embedding\":[0.1]}]}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        slow.start();
        try {
            HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                    "http://127.0.0.1:" + slow.getAddress().getPort() + "/embeddings",
                    "text-embedding-v3", 1024, "sk-test-key",
                    org.apache.http.impl.client.HttpClients.createDefault(), 300);

            long start = System.nanoTime();
            assertThatThrownBy(() -> provider.embed("制度"))
                    .isInstanceOf(EmbeddingException.class);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;

            // 远小于服务端自身的 3000ms → 说明是被客户端超时掐断的
            assertThat(elapsedMs).isLessThan(2000);
        } finally {
            slow.stop(0);
        }
    }

    @Test
    @DisplayName("服务不可用时抛异常——由编排器降级为关键词通路")
    void unavailableServiceThrows() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(
                "http://127.0.0.1:" + closedPort + "/embeddings", "text-embedding-v3", 1024,
                "sk-test-key");

        assertThatThrownBy(() -> provider.embed("制度"))
                .isInstanceOf(EmbeddingException.class);
    }
}
