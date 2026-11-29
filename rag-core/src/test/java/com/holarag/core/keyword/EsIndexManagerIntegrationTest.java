package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ES 索引管理与全量重建集成测试（连真实 ES）。
 */
class EsIndexManagerIntegrationTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String REBUILD_INDEX = "hola_rag_chunk_rebuild_itest";
    private static final String DELETE_INDEX = "hola_rag_chunk_delete_itest";

    private static ElasticsearchClient client;
    private static boolean available;

    @BeforeAll
    static void setUp() {
        try {
            RestClient restClient = RestClient.builder(HttpHost.create(ES_URI)).build();
            client = new ElasticsearchClient(new RestClientTransport(restClient, new JacksonJsonpMapper()));
            available = client.ping().value();
        } catch (RuntimeException | IOException e) {
            available = false;
        }
    }

    @AfterAll
    static void tearDown() throws IOException {
        if (available && client != null) {
            client.indices().delete(d -> d.index(REBUILD_INDEX));
            client.indices().delete(d -> d.index(DELETE_INDEX));
            client._transport().close();
        }
    }

    @Test
    @DisplayName("清空索引后可依据权威源完整重建，分片数一致")
    void rebuildsFromAuthoritativeSource() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        EsIndexManager manager = new EsIndexManager(
                client, REBUILD_INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));
        manager.ensureIndex();

        // Given 权威源（模拟 MySQL）中的三个分片
        Map<String, Map<String, Object>> authoritative = new LinkedHashMap<>();
        authoritative.put("chunk-1", EsIndexManager.chunkDocument(
                "chunk-1", "doc-1", 1L, "向量检索与混合召回策略",
                "t1", "tech", List.of("public"), List.of("g_rd")));
        authoritative.put("chunk-2", EsIndexManager.chunkDocument(
                "chunk-2", "doc-1", 1L, "权限过滤前置与回表校验",
                "t1", "tech", List.of("public"), List.of("g_rd")));
        authoritative.put("chunk-3", EsIndexManager.chunkDocument(
                "chunk-3", "doc-2", 1L, "分块策略与向量入库",
                "t1", "tech", List.of("internal"), List.of("g_ops")));

        // When 重建
        int count = manager.rebuildFromAuthoritativeSource(authoritative);

        // Then 分片数与权威源一致
        assertThat(count).isEqualTo(3);
        long docs = client.count(c -> c.index(REBUILD_INDEX)).count();
        assertThat(docs).isEqualTo(3L);

        // 且重建后仍可按过滤条件检索
        ElasticsearchClientAdapter adapter = new ElasticsearchClientAdapter(client);
        EsKeywordIndex index = new EsKeywordIndex(adapter, REBUILD_INDEX);
        List<KeywordHit> hits = index.search("混合召回", 10, Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("public")));
        assertThat(hits).extracting(KeywordHit::chunkId).containsExactly("chunk-1");
    }

    @Test
    @DisplayName("删除分片后索引中不再命中该分片")
    void deletesChunks() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        EsIndexManager manager = new EsIndexManager(
                client, DELETE_INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));
        manager.ensureIndex();
        manager.bulkIndex(Map.of("chunk-x", EsIndexManager.chunkDocument(
                "chunk-x", "doc-x", 1L, "待删除的分片内容",
                "t1", "tech", List.of("public"), List.of("g_rd"))));

        manager.deleteChunks(List.of("chunk-x"));

        long docs = client.count(c -> c.index(DELETE_INDEX)).count();
        assertThat(docs).isZero();
    }
}
