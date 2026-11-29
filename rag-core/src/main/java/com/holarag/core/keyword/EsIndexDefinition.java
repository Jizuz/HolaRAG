package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch._types.mapping.Property;

import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ES 索引定义（mapping）。
 *
 * <p><b>字段类型的关键约束</b>：过滤字段必须为 {@code keyword}。若用 {@code text}，
 * 过滤会走分词匹配而非精确匹配，「任一命中」的语义将失效，且无法与 Qdrant 的
 * {@code MatchAny} 对齐。
 *
 * <p><b>分词器降级</b>：IK 是第三方插件，部署环境未必安装。探测不到时降级为内置
 * {@code standard} 分词器——中文按单字切分，召回质量下降但链路可用。
 */
public class EsIndexDefinition {

    private static final Logger log = LoggerFactory.getLogger(EsIndexDefinition.class);

    /** 正文字段（分片全文）。 */
    public static final String FIELD_CONTENT = "chunk_text";

    /** 分片 ID 字段。 */
    public static final String FIELD_CHUNK_ID = "chunk_id";

    /** 文档 ID 字段。 */
    public static final String FIELD_DOC_ID = "doc_id";

    /** 版本号字段。 */
    public static final String FIELD_VERSION = "version";

    /** 过滤字段：租户。 */
    public static final String FIELD_TENANT_ID = "tenant_id";

    /** 过滤字段：业务域。 */
    public static final String FIELD_BIZ_DOMAIN = "biz_domain";

    /** 过滤字段：权限标签（数组，任一命中）。 */
    public static final String FIELD_PERMISSION_TAG = "permission_tag";

    /** 过滤字段：授权组（数组，任一命中）。 */
    public static final String FIELD_ACL_GROUP = "acl_group";

    private final String indexAnalyzer;
    private final String searchAnalyzer;
    private final boolean degraded;

    private EsIndexDefinition(String indexAnalyzer, String searchAnalyzer, boolean degraded) {
        this.indexAnalyzer = indexAnalyzer;
        this.searchAnalyzer = searchAnalyzer;
        this.degraded = degraded;
    }

    /**
     * 按指定分词器定义索引（不做可用性探测）。
     */
    public static EsIndexDefinition of(String indexAnalyzer, String searchAnalyzer) {
        return new EsIndexDefinition(indexAnalyzer, searchAnalyzer, false);
    }

    /**
     * 按分词器可用性定义索引：不可用时降级为内置分词器。
     */
    public static EsIndexDefinition withFallback(String indexAnalyzer,
                                                 String searchAnalyzer,
                                                 EsAnalyzerAvailability availability) {
        if (availability.supports(indexAnalyzer)) {
            return new EsIndexDefinition(indexAnalyzer, searchAnalyzer, false);
        }
        String fallbackIndex = EsAnalyzerAvailability.BUILTIN_ANALYZER;
        String fallbackSearch = availability.supports(EsAnalyzerAvailability.BUILTIN_CJK_ANALYZER)
                ? EsAnalyzerAvailability.BUILTIN_CJK_ANALYZER
                : EsAnalyzerAvailability.BUILTIN_ANALYZER;
        log.warn("[EsIndex] 分词器 {} 不可用，降级为 {}（中文按单字切分，召回质量下降）",
                indexAnalyzer, fallbackIndex);
        return new EsIndexDefinition(fallbackIndex, fallbackSearch, true);
    }

    public String indexAnalyzer() {
        return indexAnalyzer;
    }

    public String searchAnalyzer() {
        return searchAnalyzer;
    }

    /**
     * 是否发生了分词器降级。
     */
    public boolean degraded() {
        return degraded;
    }

    /**
     * 生成 mapping 的 properties 部分。
     */
    public Map<String, Object> properties() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put(FIELD_CONTENT, Map.of(
                "type", "text",
                "analyzer", indexAnalyzer,
                "search_analyzer", searchAnalyzer));
        properties.put(FIELD_CHUNK_ID, Map.of("type", "keyword"));
        properties.put(FIELD_DOC_ID, Map.of("type", "keyword"));
        properties.put(FIELD_VERSION, Map.of("type", "long"));
        properties.put(FIELD_TENANT_ID, Map.of("type", "keyword"));
        properties.put(FIELD_BIZ_DOMAIN, Map.of("type", "keyword"));
        // 数组字段：ES 的 terms 查询天然是「任一命中」，与 Qdrant MatchAny 对齐
        properties.put(FIELD_PERMISSION_TAG, Map.of("type", "keyword"));
        properties.put(FIELD_ACL_GROUP, Map.of("type", "keyword"));
        return properties;
    }

    /**
     * 生成完整的建索引请求体。
     */
    public Map<String, Object> body() {
        return Map.of("mappings", Map.of("properties", properties()));
    }

    /**
     * 生成 ES 客户端可直接使用的 mapping。
     *
     * <p>过滤字段一律 {@code keyword}——用 {@code text} 会走分词匹配，
     * 「任一命中」语义失效，且无法与 Qdrant 的 {@code MatchAny} 对齐。
     */
    public Map<String, Property> mapping() {
        Map<String, Property> mapping = new LinkedHashMap<>();
        mapping.put(FIELD_CONTENT, Property.of(p -> p.text(t -> t
                .analyzer(indexAnalyzer)
                .searchAnalyzer(searchAnalyzer))));
        mapping.put(FIELD_CHUNK_ID, Property.of(p -> p.keyword(k -> k)));
        mapping.put(FIELD_DOC_ID, Property.of(p -> p.keyword(k -> k)));
        mapping.put(FIELD_VERSION, Property.of(p -> p.long_(l -> l)));
        mapping.put(FIELD_TENANT_ID, Property.of(p -> p.keyword(k -> k)));
        mapping.put(FIELD_BIZ_DOMAIN, Property.of(p -> p.keyword(k -> k)));
        mapping.put(FIELD_PERMISSION_TAG, Property.of(p -> p.keyword(k -> k)));
        mapping.put(FIELD_ACL_GROUP, Property.of(p -> p.keyword(k -> k)));
        return mapping;
    }
}
