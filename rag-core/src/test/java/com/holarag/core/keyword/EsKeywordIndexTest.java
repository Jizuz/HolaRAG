package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EsKeywordIndex 行为测试（TDD 红阶段）。
 *
 * <p>使用记录请求的假客户端捕获发出的 SearchRequest，从而在不依赖真实 ES 的前提下
 * 断言查询语义。真实 ES 集成验证属后续阶段（需 Testcontainers 或外部实例）。
 */
class EsKeywordIndexTest {

    @Test
    @DisplayName("权限标签数组以 terms 查询表达「任一命中」，不得产生 AND 语义")
    void permissionTagArrayUsesTermsQuery() {
        // Given 一个捕获请求的假客户端
        RecordingEsClient client = new RecordingEsClient();
        EsKeywordIndex index = new EsKeywordIndex(client, "kb_chunk");

        // When 以含数组权限过滤的检索条件查询
        index.search("混合召回", 10, Map.of(
                "tenant_id", "t1",
                "permission_tag", List.of("public", "internal"),
                "acl_group", List.of("g_rd")));

        // Then 请求中含 terms 查询（数组任一命中语义）
        String queryJson = client.lastRequest != null ? client.lastRequest.query().toString() : "";
        assertThat(queryJson).contains("terms");
        assertThat(queryJson).doesNotContain("match_phrase");
    }

    @Test
    @DisplayName("租户与业务域以 term 查询精确过滤")
    void tenantAndDomainUseTermQuery() {
        RecordingEsClient client = new RecordingEsClient();
        EsKeywordIndex index = new EsKeywordIndex(client, "kb_chunk");

        index.search("查询", 5, Map.of(
                "tenant_id", "t1",
                "biz_domain", "tech"));

        String queryJson = client.lastRequest != null ? client.lastRequest.query().toString() : "";
        assertThat(queryJson).contains("term");
        assertThat(queryJson).contains("tenant_id");
        assertThat(queryJson).contains("biz_domain");
    }

    @Test
    @DisplayName("只带租户条件时不产生多余过滤")
    void onlyTenantConditionMeansNoExtraFilters() {
        RecordingEsClient client = new RecordingEsClient();
        EsKeywordIndex index = new EsKeywordIndex(client, "kb_chunk");

        index.search("查询", 5, Map.of("tenant_id", "t1"));

        assertThat(client.lastRequest).isNotNull();
        String queryJson = client.lastRequest.query().toString();
        assertThat(queryJson).contains("tenant_id");
        // 除租户外不应凭空产生别的过滤条件
        assertThat(queryJson).doesNotContain("biz_domain").doesNotContain("permission_tag");
    }

    @Test
    @DisplayName("命中结果映射为 KeywordHit 并携带 chunkId 与相关度")
    void mapsHitsToKeywordHit() {
        RecordingEsClient client = new RecordingEsClient();
        client.stubHits = List.of(
                new EsHit("_id-1", 2.5d),
                new EsHit("_id-2", 1.0d));
        EsKeywordIndex index = new EsKeywordIndex(client, "kb_chunk");

        List<KeywordHit> hits = index.search("查询", 10, Map.of("tenant_id", "t1"));

        assertThat(hits).extracting(KeywordHit::chunkId).containsExactly("_id-1", "_id-2");
        assertThat(hits.get(0).score()).isEqualTo(2.5d);
    }

    /**
     * 假客户端：记录最后一次 SearchRequest，并返回预置命中。
     */
    static final class RecordingEsClient extends EsClientAdapter {
        SearchRequest lastRequest;
        List<EsHit> stubHits = List.of();

        @Override
        public Object search(SearchRequest request) {
            this.lastRequest = request;
            return null;
        }

        @Override
        public List<EsHit> hits(SearchRequest request) {
            return stubHits;
        }
    }
}
