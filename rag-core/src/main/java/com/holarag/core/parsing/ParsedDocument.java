package com.holarag.core.parsing;

import java.util.Map;

/**
 * 解析产物：正文 + 元数据。
 *
 * @param docType   判定出的文档类型
 * @param content   清洗后的正文
 * @param metadata  解析元数据（如页数、标题、作者）
 * @param sourceType 来源类型：FILE / WEB
 */
public record ParsedDocument(String docType,
                             String content,
                             Map<String, String> metadata,
                             SourceType sourceType) {

    public enum SourceType {
        /** 本地文件或对象存储文件。 */
        FILE,
        /** 网页抓取。 */
        WEB
    }

    public ParsedDocument {
        metadata = metadata == null ? Map.of() : Map.copyOf(metadata);
    }
}
