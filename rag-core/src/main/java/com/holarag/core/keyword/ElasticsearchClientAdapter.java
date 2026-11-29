package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于官方 ES Java 客户端的适配实现。
 *
 * <p>把客户端调用收敛到 {@link EsClientAdapter} 之后，查询构造逻辑可脱离真实集群测试。
 */
public class ElasticsearchClientAdapter extends EsClientAdapter {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchClientAdapter.class);

    private final ElasticsearchClient client;

    public ElasticsearchClientAdapter(ElasticsearchClient client) {
        this.client = client;
    }

    @Override
    public Object search(SearchRequest request) {
        try {
            SearchResponse<?> response = client.search(request, Object.class);
            return response;
        } catch (IOException e) {
            throw new EsAccessException("ES 检索失败", e);
        }
    }

    @Override
    public List<EsHit> hits(SearchRequest request) {
        try {
            SearchResponse<?> response = client.search(request, Object.class);
            List<EsHit> hits = new ArrayList<>();
            for (Hit<?> hit : response.hits().hits()) {
                hits.add(new EsHit(hit.id(), hit.score() == null ? 0d : hit.score()));
            }
            return hits;
        } catch (IOException e) {
            throw new EsAccessException("ES 检索失败", e);
        }
    }

    /**
     * 列出已安装的分词器，用于判断 IK 是否可用。
     */
    public EsAnalyzerAvailability analyzerAvailability() {
        if (supportsAnalyzer("ik_max_word")) {
            return EsAnalyzerAvailability.of(Set.of("ik_max_word", "ik_smart"));
        }
        return EsAnalyzerAvailability.builtinOnly();
    }

    /**
     * 探测某分词器是否可用。
     *
     * <p>用「建一个临时索引并指定该分词器」来探测：分词器不存在时 ES 会直接拒绝建索引。
     * 这比解析插件列表更可靠——插件装了不等于分词器注册成功。
     */
    public boolean supportsAnalyzer(String analyzer) {
        String probeIndex = "hola_analyzer_probe";
        try {
            client.indices().create(c -> c
                    .index(probeIndex)
                    .mappings(m -> m.properties("probe_field",
                            Property.of(p -> p.text(t -> t.analyzer(analyzer))))));
            return true;
        } catch (IOException | RuntimeException e) {
            log.info("[EsClient] 分词器 {} 不可用: {}", analyzer, e.getMessage());
            return false;
        } finally {
            try {
                client.indices().delete(d -> d.index(probeIndex));
            } catch (IOException | RuntimeException ignore) {
                // 探测索引未创建或删除失败，均可忽略
            }
        }
    }

    /**
     * 判断某个查询是否为合法的过滤条件构造结果（供调试与断言使用）。
     */
    static String describe(Query query) {
        return query == null ? "" : query.toString();
    }
}
