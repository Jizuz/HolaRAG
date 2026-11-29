package com.holarag.web.retrieval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.auth.Visibility;
import com.holarag.core.chunk.JdbcChunkRepository;
import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.retrieval.RetrievalOutcome;
import com.holarag.core.retrieval.RetrievalService;
import com.holarag.core.retrieval.VisibilityFilterFactory;
import com.holarag.core.vector.QdrantVectorIndex;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorPoint;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 检索端到端集成测试（TDD 红阶段，任务 4.2）。
 *
 * <p>串起：<b>写入侧产出的分片 → 向量写入 → 检索 → 回表校验 → 返回权威源正文</b>。
 * Qdrant 用 JDK HTTP 服务器当夹具（本机 Qdrant 不可达），其余为真实实现。
 *
 * <p>最要紧的一条：<b>无权用户的检索结果中不得出现越权内容</b>——
 * 前置过滤与回表校验任一失效都会在这里暴露。
 */
class RetrievalEndToEndIntegrationTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final List<String> createdDocIds = new ArrayList<>();
    private HttpServer qdrant;
    private String qdrantUrl;
    private final List<String> indexedChunkIds = new ArrayList<>();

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

    @BeforeEach
    void startQdrantFixture() throws IOException {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        indexedChunkIds.clear();
        qdrant = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        qdrant.createContext("/", exchange -> {
            // 搜索请求：返回已写入的分片（模拟向量召回）
            StringBuilder result = new StringBuilder();
            for (String chunkId : indexedChunkIds) {
                if (result.length() > 0) {
                    result.append(',');
                }
                result.append("{\"id\":\"").append(chunkId)
                        .append("\",\"score\":0.87,\"payload\":{}}");
            }
            byte[] body = ("{\"result\":[" + result + "]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
            exchange.close();
        });
        qdrant.start();
        qdrantUrl = "http://127.0.0.1:" + qdrant.getAddress().getPort();
    }

    @AfterEach
    void cleanUp() {
        if (qdrant != null) {
            qdrant.stop(0);
        }
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("端到端：分片入向量库 → 检索 → 回表 → 返回权威源正文")
    void retrieveReturnsAuthoritativeContent() {
        String docId = insertDoc("tenant-1", "hr");
        createdDocIds.add(docId);
        String chunkId = insertChunk(docId, "权威源正文", "tenant-1", "hr",
                List.of("tag-a"), List.of("group-a"));

        VectorIndex vectorIndex = new QdrantVectorIndex(qdrantUrl, "test_collection");
        vectorIndex.upsertBatch(List.of(new VectorPoint(chunkId, docId, 1L,
                new float[]{0.1f, 0.2f}, "tenant-1", "hr", List.of("tag-a"), List.of("group-a"))));
        indexedChunkIds.add(chunkId);

        RetrievalService service = service(vectorIndex);
        RetrievalOutcome outcome = service.retrieve("制度", 5, visibility("tenant-1", "hr"));

        assertThat(outcome.chunks()).hasSize(1);
        assertThat(outcome.chunks().get(0).content()).isEqualTo("权威源正文");
        assertThat(outcome.chunks().get(0).chunkId()).isEqualTo(chunkId);
    }

    @Test
    @DisplayName("无权用户的检索结果中不含越权内容")
    void unauthorizedUserGetsNoContent() {
        String docId = insertDoc("tenant-1", "hr");
        createdDocIds.add(docId);
        String chunkId = insertChunk(docId, "越权正文", "tenant-1", "hr",
                List.of("tag-a"), List.of("group-a"));

        VectorIndex vectorIndex = new QdrantVectorIndex(qdrantUrl, "test_collection");
        vectorIndex.upsertBatch(List.of(new VectorPoint(chunkId, docId, 1L,
                new float[]{0.1f}, "tenant-1", "hr", List.of("tag-a"), List.of("group-a"))));
        indexedChunkIds.add(chunkId);

        RetrievalService service = service(vectorIndex);
        // 另一个租户、另一个业务域的用户
        RetrievalOutcome outcome = service.retrieve("制度", 5, visibility("tenant-2", "finance"));

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected()).isNotEmpty();
    }

    @Test
    @DisplayName("已失效的分片不出现在检索结果中")
    void invalidatedChunkIsNotReturned() {
        String docId = insertDoc("tenant-1", "hr");
        createdDocIds.add(docId);
        String chunkId = insertChunk(docId, "旧正文", "tenant-1", "hr",
                List.of("tag-a"), List.of("group-a"));
        jdbc.update("UPDATE doc_chunk SET status = 'DELETED' WHERE chunk_id = ?", chunkId);

        VectorIndex vectorIndex = new QdrantVectorIndex(qdrantUrl, "test_collection");
        vectorIndex.upsertBatch(List.of(new VectorPoint(chunkId, docId, 1L,
                new float[]{0.1f}, "tenant-1", "hr", List.of("tag-a"), List.of("group-a"))));
        indexedChunkIds.add(chunkId);

        RetrievalOutcome outcome = service(vectorIndex).retrieve("制度", 5, visibility("tenant-1", "hr"));

        assertThat(outcome.chunks()).isEmpty();
        assertThat(outcome.rejected().get(0).reason()).contains("失效");
    }

    // ---------- 夹具 ----------

    private RetrievalService service(VectorIndex vectorIndex) {
        RetrievalOrchestrator orchestrator = new RetrievalOrchestrator(
                vectorIndex, new StubKeywordIndex(), query -> new float[]{0.1f});
        return new RetrievalService(orchestrator, new JdbcChunkRepository(jdbc),
                new VisibilityFilterFactory());
    }

    private static Visibility visibility(String tenantId, String bizDomain) {
        return new Visibility("user-1", tenantId, Set.of(bizDomain),
                Set.of("tag-a"), Set.of("group-a"));
    }

    private String insertDoc(String tenantId, String bizDomain) {
        String docId = UUID.randomUUID().toString();
        createdDocIds.add(docId);
        jdbc.update("""
                INSERT INTO doc_info (doc_id, tenant_id, object_key, doc_type, biz_domain,
                                      permission_tag, acl_group, status, content_hash, version)
                VALUES (?, ?, ?, 'text', ?, CAST(? AS JSON), CAST(? AS JSON), 'ACTIVE', ?, 1)
                """,
                docId, tenantId, "obj/" + docId, bizDomain, "[\"tag-a\"]", "[\"group-a\"]",
                "a".repeat(64));
        return docId;
    }

    private String insertChunk(String docId, String content, String tenantId, String bizDomain,
                               List<String> tags, List<String> groups) {
        String chunkId = UUID.randomUUID().toString();
        jdbc.update("""
                INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, heading_path,
                                       chunk_strategy, tenant_id, biz_domain, permission_tag, acl_group,
                                       content_hash, occurrence_no, vector_indexed, status, version)
                VALUES (?, ?, ?, 'text', '标题', 'recursive-character', ?, ?,
                        CAST(? AS JSON), CAST(? AS JSON), ?, 0, 0, 'ACTIVE', 1)
                """,
                chunkId, docId, content, tenantId, bizDomain, toJson(tags), toJson(groups),
                UUID.randomUUID().toString().replace("-", ""));
        return chunkId;
    }

    private static String toJson(List<String> values) {
        try {
            return new ObjectMapper().writeValueAsString(values);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    static final class StubKeywordIndex implements KeywordIndex {
        @Override
        public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
            return List.of();
        }
    }
}
