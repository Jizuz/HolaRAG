package com.holarag.core.parsing;

/**
 * 解析上下文：解析过程中的可变输入与上限约束。
 *
 * @param maxPages      单文档最大页数（超出即失败），0 表示不限
 * @param maxCells      单文档最大单元格数（超出即失败），0 表示不限
 * @param maxContentBytes 单文档最大内容字节数，0 表示不限
 */
public record ParseContext(int maxPages, int maxCells, int maxContentBytes) {

    public static ParseContext defaults() {
        return new ParseContext(0, 0, 0);
    }
}
