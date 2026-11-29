package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 关键词召回集成测试：连真实 ES 验证索引 mapping、写入与过滤命中。
 *
 * <p>ES 不可用时跳过（不因缺少外部依赖而使构建失败）。
 */
class EsKeywordIndexIntegrationTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String INDEX = "hola_rag_chunk_itest";

    private static ElasticsearchClient client;
    private static boolean available;

    @BeforeAll
    static void setUp() {
        try {
            RestClient restClient = RestClient.builder(HttpHost.create(ES_URI)).build();
            RestClientTransport transport = new RestClientTransport(restClient, new JacksonJsonpMapper());
            client = new ElasticsearchClient(transport);
            available = client.ping().value();
        } catch (RuntimeException | IOException e) {
            available = false;
        }
    }

    @AfterAll
    static void tearDown() throws IOException {
        if (available && client != null) {
            client.indices().delete(d -> d.index(INDEX));
            client._transport().close();
        }
    }

    @Test
    @DisplayName("写入后可按 keyword 精确过滤命中，且数组过滤为任一命中语义")
    void writesAndFiltersByKeyword() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        // Given 按 mapping 建索引（过滤字段 keyword，正文 IK 分词）
        EsIndexDefinition definition = EsIndexDefinition.of("ik_max_word", "ik_smart");
        client.indices().create(c -> c
                .index(INDEX)
                .mappings(m -> m.properties(definition.mapping())));

        // When 写入两个分片，分属不同租户与权限标签
        BulkRequest.Builder bulk = new BulkRequest.Builder();
        bulk.operations(BulkOperation.of(o -> o.index(i -> i
                .index(INDEX)
                .id("chunk-1")
                .document(Map.of(
                        "chunk_text", "本文档介绍向量检索的基本原理与混合召回策略",
                        "chunk_id", "chunk-1",
                        "doc_id", "doc-1",
                        "version", 1L,
                        "tenant_id", "t1",
                        "biz_domain", "tech",
                        "permission_tag", List.of("public", "internal"),
                        "acl_group", List.of("g_rd"))))));
        bulk.operations(BulkOperation.of(o -> o.index(i -> i
                .index(INDEX)
                .id("chunk-2")
                .document(Map.of(
                        "chunk_text", "另一份无关文档",
                        "chunk_id", "chunk-2",
                        "doc_id", "doc-2",
                        "version", 1L,
                        "tenant_id", "t2",
                        "biz_domain", "hr",
                        "permission_tag", List.of("secret"),
                        "acl_group", List.of("g_hr"))))));
        BulkResponse bulkResponse = client.bulk(bulk.build());
        assertThat(bulkResponse.errors()).isFalse();
        client.indices().refresh(r -> r.index(INDEX));

        // Then 按租户 + 权限标签过滤，只命中第一个分片
        ElasticsearchClientAdapter adapter = new ElasticsearchClientAdapter(client);
        EsKeywordIndex index = new EsKeywordIndex(adapter, INDEX);

        List<KeywordHit> hits = index.search("混合召回", 10, Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("public")));

        assertThat(hits).extracting(KeywordHit::chunkId).containsExactly("chunk-1");

        // 且过滤为「任一命中」：传入 internal（该分片也有）仍应命中
        List<KeywordHit> hits2 = index.search("混合召回", 10, Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("internal")));
        assertThat(hits2).extracting(KeywordHit::chunkId).containsExactly("chunk-1");

        // 换租户则不命中
        List<KeywordHit> hits3 = index.search("混合召回", 10, Map.of(
                "tenant_id", "t2",
                "permission_tag", List.of("public")));
        assertThat(hits3).isEmpty();
    }

    @Test
    @DisplayName("IK 分词器可用时中文按词切分，而非单字")
    void chineseIsTokenizedByWords() {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        EsAnalyzerAvailability availability =
                new ElasticsearchClientAdapter(client).analyzerAvailability();

        assertThat(availability.supports("ik_max_word"))
                .as("当前 ES 应安装 IK 插件，否则中文召回质量显著下降")
                .isTrue();
    }
}
