package com.holarag.core.keyword;

import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.IndexableChunk;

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
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 关键词索引重建集成测试（连真实 ES，TDD 红阶段，任务 1.3）。
 *
 * <p>关键断言不只是「分片数对得上」，还要<b>过滤条件能命中</b>——
 * 这正是此前失效的地方：mapping 不符时过滤打在 text 字段上，一条都召不回来。
 */
class KeywordIndexRebuilderIntegrationTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String REBUILD_INDEX = "hola_rag_chunk_rebuilder_itest";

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
        if (available && client != null
                && client.indices().exists(e -> e.index(REBUILD_INDEX)).value()) {
            client.indices().delete(d -> d.index(REBUILD_INDEX));
            client._transport().close();
        }
    }

    @Test
    @DisplayName("重建后分片数与权威源一致，且按过滤字段能召回")
    void rebuildsAndFilterMatches() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        EsIndexManager manager = new EsIndexManager(
                client, REBUILD_INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));
        KeywordIndexRebuilder rebuilder =
                new KeywordIndexRebuilder(new StubChunkIndexSource(), manager);

        // When 重建
        int count = rebuilder.rebuildAll();

        // Then 分片数与权威源一致
        assertThat(count).isEqualTo(3);
        assertThat(client.count(c -> c.index(REBUILD_INDEX)).count()).isEqualTo(3);

        // And 按过滤字段（tenant / biz_domain / permission_tag / acl_group）能召回
        long matched = client.count(c -> c.index(REBUILD_INDEX).query(q -> q.bool(b -> b
                .filter(f -> f.term(t -> t.field("tenant_id").value("t1")))))).count();
        assertThat(matched).isEqualTo(3);

        // And mapping 校验判定为相符（过滤字段都是 keyword）
        assertThat(manager.ensureIndexWithMappingCheck().matched()).isTrue();
    }

    /** 测试替身：三个生效分片。 */
    static final class StubChunkIndexSource implements ChunkIndexSource {

        @Override
        public List<IndexableChunk> loadActiveChunks() {
            return List.of(
                    new IndexableChunk("c1", "d1", 1L, "权限过滤前置与回表校验",
                            "t1", "tech", List.of("public"), List.of("g_rd")),
                    new IndexableChunk("c2", "d1", 1L, "分块策略与向量入库",
                            "t1", "tech", List.of("public"), List.of("g_rd")),
                    new IndexableChunk("c3", "d2", 1L, "向量检索与混合召回策略",
                            "t1", "tech", List.of("internal"), List.of("g_ops")));
        }
    }
}
