package com.holarag.core.retrieval;

/**
 * 检索模式，标注本次检索实际生效的召回通路。
 *
 * <p>与 README §7.2 降级矩阵的 {@code mode} 字段一一对应。
 */
public enum RetrievalMode {
    /** 两路召回均正常。 */
    BOTH,
    /** 仅稠密向量通路生效（关键词通路降级或单字 query 降级）。 */
    VECTOR_ONLY,
    /** 仅关键词通路生效（向量通路降级）。 */
    KEYWORD_ONLY,
    /** 两路均不可用。 */
    NONE
}
