package com.holarag.core.parsing;

/**
 * 文档解析器抽象。
 *
 * <p>与 {@code KeywordIndex} 形态一致：抽象层面向业务，实现层面向外部库，
 * 实现可被替换为测试替身（design D2）。
 */
public interface DocumentParser {

    /**
     * 解析文档。
     *
     * @param source  输入源
     * @param context 解析上下文（含各项上限）
     * @return 解析产物
     * @throws ParseException 解析失败（类型不支持 / 解析出错 / 正文为空 / 超限）
     */
    ParsedDocument parse(DocumentSource source, ParseContext context);

    /**
     * 是否支持该文档类型。
     */
    boolean supports(String docType);
}
