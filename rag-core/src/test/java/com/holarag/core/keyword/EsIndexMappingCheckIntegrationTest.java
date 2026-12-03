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
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 索引 mapping 校验集成测试（连真实 ES，TDD 红阶段，任务 1.1）。
 *
 * <p>背景：过滤字段若被建成 {@code text}，分词后匹配不上，
 * 关键词召回**恒为空**且无任何告警——这正是本次要防的静默失效。
 */
class EsIndexMappingCheckIntegrationTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String WRONG_INDEX = "hola_rag_chunk_wrongmapping_itest";
    private static final String RIGHT_INDEX = "hola_rag_chunk_rightmapping_itest";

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
            deleteIfExists(WRONG_INDEX);
            deleteIfExists(RIGHT_INDEX);
            client._transport().close();
        }
    }

    /** 删除索引（不存在时忽略）。 */
    private static void deleteIfExists(String index) throws IOException {
        if (client.indices().exists(e -> e.index(index)).value()) {
            client.indices().delete(d -> d.index(index));
        }
    }

    @Test
    @DisplayName("过滤字段被建成 text 时判定 mapping 不符")
    void detectsTextMappingAsMismatch() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        // Given 一个「过滤字段是 text」的索引（模拟老索引 / 手工建的索引）
        deleteIfExists(WRONG_INDEX);
        client.indices().create(c -> c.index(WRONG_INDEX).mappings(m -> m
                .properties("tenant_id", p -> p.text(t -> t))
                .properties("biz_domain", p -> p.text(t -> t))
                .properties("permission_tag", p -> p.text(t -> t))
                .properties("acl_group", p -> p.text(t -> t))));

        EsIndexManager manager = new EsIndexManager(
                client, WRONG_INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));

        // When 校验既有索引
        EsIndexManager.MappingCheck check = manager.ensureIndexWithMappingCheck();

        // Then 判定为不符
        assertThat(check.matched()).isFalse();
        assertThat(check.mismatchedFields()).contains("tenant_id", "biz_domain");
    }

    @Test
    @DisplayName("过滤字段是 keyword 时判定 mapping 相符")
    void detectsKeywordMappingAsMatch() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        deleteIfExists(RIGHT_INDEX);
        EsIndexManager manager = new EsIndexManager(
                client, RIGHT_INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));
        manager.ensureIndex();

        EsIndexManager.MappingCheck check = manager.ensureIndexWithMappingCheck();

        assertThat(check.matched()).isTrue();
        assertThat(check.mismatchedFields()).isEmpty();
    }
}
