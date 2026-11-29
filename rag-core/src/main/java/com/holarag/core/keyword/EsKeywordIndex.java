package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.BoolQuery;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch._types.query_dsl.TermsQueryField;
import co.elastic.clients.elasticsearch.core.SearchRequest;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 基于 Elasticsearch BM25 的关键词召回实现。
 *
 * <p><b>过滤语义（关键）</b>：过滤字段的值为数组时，用 {@code terms} 查询表达
 * 「任一命中」（OR），与 Qdrant 的 {@code MatchAny} 完全对齐。单值字段用 {@code term}。
 * 绝不可改用会产生 AND 语义的查询——那会让无权分片进入候选池、回表再被剔除，
 * 最终 top_k 被挤空，故障表现为召回率断崖下跌而非报错，极难定位。
 */
public class EsKeywordIndex implements KeywordIndex {

    /** 正文字段名（分片正文）。 */
    public static final String FIELD_CONTENT = "chunk_text";

    /** 需要按数组（任一命中）解释的过滤字段。 */
    private static final List<String> ARRAY_FILTER_FIELDS = List.of("permission_tag", "acl_group");

    private final EsClientAdapter client;
    private final String indexName;
    private final String contentField;

    public EsKeywordIndex(EsClientAdapter client, String indexName) {
        this(client, indexName, FIELD_CONTENT);
    }

    public EsKeywordIndex(EsClientAdapter client, String indexName, String contentField) {
        this.client = client;
        this.indexName = indexName;
        this.contentField = contentField;
    }

    @Override
    @CircuitBreaker(name = "keyword")
    public List<KeywordHit> search(String query, int topK, Map<String, Object> filter) {
        // 守卫先于任何请求构造：缺租户条件就不该走到 ES
        requireTenantCondition(filter);
        SearchRequest request = buildRequest(query, topK, filter);
        client.search(request);
        return client.hits(request).stream()
                .map(h -> new KeywordHit(h.chunkId(), h.score()))
                .toList();
    }

    /**
     * 构造检索请求。过滤条件与正文匹配以 bool 的 must/filter 组合：
 * must 放正文匹配，filter 放各过滤条件。
 */
    SearchRequest buildRequest(String query, int topK, Map<String, Object> filter) {
        Query bodyMatch = Query.of(q -> q.match(m -> m.field(contentField).query(query)));

        List<Query> filters = buildFilters(filter);

        Query finalQuery;
        if (filters.isEmpty()) {
            finalQuery = bodyMatch;
        } else {
            finalQuery = Query.of(q -> q.bool(b -> b
                    .must(bodyMatch)
                    .filter(filters)));
        }

        return SearchRequest.of(r -> r
                .index(indexName)
                .query(finalQuery)
                .size(topK));
    }

    /**
     * 构造过滤条件列表。数组字段用 terms（任一命中），单值字段用 term（精确）。
 */
    /**
     * 强制携带租户条件。
     *
     * <p><b>不补默认租户</b>：默认租户是猜的，猜错就是<b>越权</b>（把 A 租户的数据返回给 B 租户）。
     * 缺租户条件的查询本身就是调用方的 bug 或攻击——宁可拒绝。
     *
     * <p>同时避免无过滤的宽查询打满 ES 集群（README §7.2 第 8 项）。
     */
    private static void requireTenantCondition(Map<String, Object> filter) {
        Object tenant = filter == null ? null : filter.get("tenant_id");
        if (tenant == null || String.valueOf(tenant).isBlank()) {
            throw new KeywordIndexException("关键词召回必须携带租户条件（tenant_id）");
        }
    }

    private List<Query> buildFilters(Map<String, Object> filter) {
        List<Query> filters = new ArrayList<>();
        if (filter == null || filter.isEmpty()) {
            return filters;
        }
        filter.forEach((field, value) -> {
            if (value == null) {
                return;
            }
            if (value instanceof Collection<?> collection) {
                List<FieldValue> values = collection.stream()
                        .filter(java.util.Objects::nonNull)
                        .map(FieldValue::of)
                        .toList();
                if (values.isEmpty()) {
                    // 空数组：不加该过滤条件，交由上层回表校验兜底
                    return;
                }
                filters.add(Query.of(q -> q.terms(t -> t
                        .field(field)
                        .terms(TermsQueryField.of(tf -> tf.value(values))))));
            } else {
                filters.add(Query.of(q -> q.term(t -> t
                        .field(field)
                        .value(String.valueOf(value)))));
            }
        });
        return filters;
    }

    /**
     * 判断字段是否按数组（任一命中）语义解释。
     *
 * <p>显式白名单而非「所有集合都是数组」——授权组与权限标签是数组，
 * 但若将来新增多值字段，需确认其语义后再纳入白名单，避免误用 terms 造成 AND/OR 语义错配。
     */
    static boolean isArrayFilterField(String field) {
        return ARRAY_FILTER_FIELDS.contains(field);
    }
}
