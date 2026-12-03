package com.holarag.web.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.holarag.core.keyword.ElasticsearchClientAdapter;
import com.holarag.core.keyword.EsAnalyzerAvailability;
import com.holarag.core.keyword.EsIndexDefinition;
import com.holarag.core.keyword.ChunkIndexSource;
import com.holarag.core.keyword.EsIndexManager;
import com.holarag.core.keyword.JdbcChunkIndexSource;
import com.holarag.core.keyword.KeywordIndexRebuilder;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Elasticsearch 相关 Bean 装配。
 *
 * <p>ES 不可用时**不阻断启动**——检索链路会降级为纯向量召回。
 */
@Configuration
@EnableConfigurationProperties(EsProperties.class)
public class ElasticsearchConfig {

    private static final Logger log = LoggerFactory.getLogger(ElasticsearchConfig.class);

    /** ES 客户端连接与读超时（毫秒），对应 README §7.2 的 keyword 实例预算。 */
    public static final int ES_TIMEOUT_MILLIS = 200;

    // destroyMethod 省略：close() 由 Transport 负责，RestClient 自实现 Closeable，
    // 显式指定会在客户端无 close 方法时导致 "Invalid destruction signature"
    public RestClient esRestClient(EsProperties properties) {
        HttpHost[] hosts = java.util.Arrays.stream(properties.getUris().split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(HttpHost::create)
                .toArray(HttpHost[]::new);
        return RestClient.builder(hosts).build();
    }

    // 不指定 destroyMethod：ElasticsearchClient 本身没有 close()，关闭由 transport 承担
    public ElasticsearchClient elasticsearchClient(RestClient esRestClient) {
        return new ElasticsearchClient(new RestClientTransport(esRestClient, new JacksonJsonpMapper()));
    }

    @Bean
    public ElasticsearchClientAdapter esClientAdapter(ElasticsearchClient client) {
        return new ElasticsearchClientAdapter(client);
    }

    /**
     * 索引定义：先探测分词器可用性，不可用时降级为内置分词器。
     */
    @Bean
    public EsIndexDefinition esIndexDefinition(EsProperties properties,
                                              ElasticsearchClientAdapter adapter) {
        EsAnalyzerAvailability availability = adapter.analyzerAvailability();
        EsIndexDefinition definition = EsIndexDefinition.withFallback(
                properties.getIndexAnalyzer(), properties.getSearchAnalyzer(), availability);
        log.info("[EsConfig] 索引定义完成 index={} analyzer={} degraded={}",
                properties.getIndexName(), definition.indexAnalyzer(), definition.degraded());
        return definition;
    }

    @Bean
    public EsIndexManager esIndexManager(ElasticsearchClient client,
                                         EsProperties properties,
                                         EsIndexDefinition definition) {
        return new EsIndexManager(client, properties.getIndexName(), definition);
    }

    /**
     * 权威源分片读取（重建回填用）。
     */
    @Bean
    public ChunkIndexSource chunkIndexSource(JdbcTemplate jdbcTemplate) {
        return new JdbcChunkIndexSource(jdbcTemplate);
    }

    /**
     * 关键词索引全量重建（从权威源回填）。
     */
    @Bean
    public KeywordIndexRebuilder keywordIndexRebuilder(ChunkIndexSource source,
                                                      EsIndexManager esIndexManager) {
        return new KeywordIndexRebuilder(source, esIndexManager);
    }
}
