package com.holarag.core.keyword;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ES 索引定义测试（TDD 红阶段）。
 *
 * <p>索引 mapping 决定了分词与过滤的正确性：正文用中文分词器，
 * 过滤字段必须是 keyword（否则无法做精确过滤），分词器缺失时须能降级。
 */
class EsIndexDefinitionTest {

    @Test
    @DisplayName("正文字段使用中文分词器，且索引侧与查询侧分词器可分别指定")
    void contentFieldUsesChineseAnalyzer() {
        EsIndexDefinition definition = EsIndexDefinition.of("ik_max_word", "ik_smart");

        Map<String, Object> properties = definition.properties();
        @SuppressWarnings("unchecked")
        Map<String, Object> content = (Map<String, Object>) properties.get(EsIndexDefinition.FIELD_CONTENT);

        assertThat(content).containsKey("analyzer");
        assertThat(content.get("analyzer")).isEqualTo("ik_max_word");
        assertThat(definition.searchAnalyzer()).isEqualTo("ik_smart");
    }

    @Test
    @DisplayName("过滤字段为 keyword 类型，保证精确过滤")
    void filterFieldsAreKeywordTyped() {
        EsIndexDefinition definition = EsIndexDefinition.of("ik_max_word", "ik_smart");

        Map<String, Object> properties = definition.properties();
        for (String field : new String[]{"tenant_id", "biz_domain", "permission_tag", "acl_group"}) {
            @SuppressWarnings("unchecked")
            Map<String, Object> prop = (Map<String, Object>) properties.get(field);
            assertThat(prop).as("字段 %s 应存在", field).isNotNull();
            assertThat(prop.get("type")).as("字段 %s 应为 keyword", field).isEqualTo("keyword");
        }
    }

    @Test
    @DisplayName("分片标识与版本号可精确检索")
    void identityFieldsAreIndexed() {
        EsIndexDefinition definition = EsIndexDefinition.of("ik_max_word", "ik_smart");

        Map<String, Object> properties = definition.properties();

        assertThat(properties).containsKeys("doc_id", "version", "chunk_id");
        @SuppressWarnings("unchecked")
        Map<String, Object> version = (Map<String, Object>) properties.get("version");
        assertThat(version.get("type")).isEqualTo("long");
    }

    @Test
    @DisplayName("分词器不可用时降级为内置分词器，索引定义仍可生成")
    void analyzerFallsBackWhenIkUnavailable() {
        // Given IK 插件未安装（部署环境无法装插件）
        EsIndexDefinition definition = EsIndexDefinition.withFallback("ik_max_word", "ik_smart",
                EsAnalyzerAvailability.builtinOnly());

        // Then 降级为内置分词器，且有降级标记
        assertThat(definition.properties()).isNotEmpty();
        assertThat(definition.degraded()).isTrue();
        assertThat(definition.searchAnalyzer()).isNotBlank();
    }
}
