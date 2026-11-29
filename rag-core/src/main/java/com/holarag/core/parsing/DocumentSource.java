package com.holarag.core.parsing;

import java.io.InputStream;

/**
 * 文档输入源。
 *
 * <p>三种来源统一为同一结构，使解析器不感知来源差异（README §2.1）。
 *
 * @param fileName    文件名（用于类型判定与元数据）
 * @param contentType 内容类型（可为空）
 * @param stream      内容流
 * @param declaredType 声明的文档类型（可为空，为空时按内容特征判定）
 */
public record DocumentSource(String fileName,
                             String contentType,
                             InputStream stream,
                             String declaredType) {

    public DocumentSource(String fileName, InputStream stream) {
        this(fileName, null, stream, null);
    }
}
