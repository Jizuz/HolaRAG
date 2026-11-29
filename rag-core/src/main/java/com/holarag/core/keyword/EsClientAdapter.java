package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch.core.SearchRequest;

import java.util.List;

/**
 * Elasticsearch 客户端适配层。
 *
 * <p>抽出这一层是为了让查询构造逻辑（尤其是过滤语义）能在单元测试中验证，
 * 而不依赖真实 ES 实例。生产实现包装官方 {@code ElasticsearchClient}。
 */
public abstract class EsClientAdapter {

    /**
     * 发起检索。
     *
     * @param request 已构造好的检索请求
     * @return ES 响应
     */
    public abstract Object search(SearchRequest request);

    /**
     * 提取命中列表。
     *
     * @param request 已发出的请求
     * @return 命中记录
     */
    public abstract List<EsHit> hits(SearchRequest request);
}
