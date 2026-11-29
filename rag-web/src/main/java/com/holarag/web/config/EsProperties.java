package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * EsProperties 相关配置。
 */
@ConfigurationProperties(prefix = "elasticsearch")
public class EsProperties {

    /** ES 地址列表，逗号分隔 */
    private String uris = "http://127.0.0.1:9200";

    /** 分片索引名 */
    private String indexName = "hola_rag_chunk";

    /** 建索引分词器（IK 优先） */
    private String indexAnalyzer = "ik_max_word";

    /** 查询分词器 */
    private String searchAnalyzer = "ik_smart";

    public String getUris() {
        return uris;
    }

    public void setUris(String uris) {
        this.uris = uris;
    }

    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String indexName) {
        this.indexName = indexName;
    }

    public String getIndexAnalyzer() {
        return indexAnalyzer;
    }

    public void setIndexAnalyzer(String indexAnalyzer) {
        this.indexAnalyzer = indexAnalyzer;
    }

    public String getSearchAnalyzer() {
        return searchAnalyzer;
    }

    public void setSearchAnalyzer(String searchAnalyzer) {
        this.searchAnalyzer = searchAnalyzer;
    }

}
