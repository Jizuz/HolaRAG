package com.holarag.core.keyword;

import java.util.Set;

/**
 * ES 分词器可用性探测结果。
 *
 * <p>IK 是第三方插件，部署环境未必安装了对应版本。探测不到时须降级为内置分词器，
 * 不能让索引创建失败。
 */
public record EsAnalyzerAvailability(Set<String> installedAnalyzers) {

    /** 内置分词器：无需插件，始终可用（中文按单字切分，质量低于 IK）。 */
    public static final String BUILTIN_ANALYZER = "standard";

    /** 内置中文分词器（smartcn 插件，非默认安装）。 */
    public static final String BUILTIN_CJK_ANALYZER = "smartcn";

    public static EsAnalyzerAvailability of(Set<String> installedAnalyzers) {
        return new EsAnalyzerAvailability(Set.copyOf(installedAnalyzers));
    }

    /**
     * 仅内置分词器可用（IK 缺失）。
     */
    public static EsAnalyzerAvailability builtinOnly() {
        return new EsAnalyzerAvailability(Set.of(BUILTIN_ANALYZER));
    }

    public boolean supports(String analyzer) {
        return analyzer != null && installedAnalyzers.contains(analyzer);
    }
}
