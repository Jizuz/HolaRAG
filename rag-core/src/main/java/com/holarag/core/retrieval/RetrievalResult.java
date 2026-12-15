package com.holarag.core.retrieval;

import java.util.List;

/**
 * 检索结果。
 *
 * @param chunks   融合排序后的分片引用
 * @param degraded 本次检索是否发生降级
 * @param mode     实际生效的召回通路
 * @param vectorCandidates  向量通路候选数
 * @param keywordCandidates 关键词通路候选数
 * @param vectorSource 实际生效的向量通道标识；向量通路未生效时为 null
 */
public record RetrievalResult(List<RetrievedChunk> chunks,
                              boolean degraded,
                              RetrievalMode mode,
                              int vectorCandidates,
                              int keywordCandidates,
                              String vectorSource) {

    public RetrievalResult(List<RetrievedChunk> chunks, boolean degraded, RetrievalMode mode) {
        this(chunks, degraded, mode, chunks == null ? 0 : chunks.size(),
                chunks == null ? 0 : chunks.size(), null);
    }

    public RetrievalResult(List<RetrievedChunk> chunks,
                           boolean degraded,
                           RetrievalMode mode,
                           int vectorCandidates,
                           int keywordCandidates) {
        this(chunks, degraded, mode, vectorCandidates, keywordCandidates, null);
    }
}
