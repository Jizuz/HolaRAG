package com.holarag.core.retrieval;

import java.util.List;

/**
 * 检索结果（回表校验后）。
 *
 * @param chunks   通过校验的分片
 * @param rejected 被剔除的分片及原因
 * @param degraded 本次检索是否降级
 * @param mode     实际生效的召回通路
 * @param vectorCandidates  向量通路候选数
 * @param keywordCandidates 关键词通路候选数
 * @param vectorSource 实际生效的向量通道标识；向量通路未生效时为 null
 */
public record RetrievalOutcome(List<RetrievedChunkDetail> chunks,
                               List<RejectedChunk> rejected,
                               boolean degraded,
                               RetrievalMode mode,
                               int vectorCandidates,
                               int keywordCandidates,
                               String vectorSource) {

    public RetrievalOutcome {
        chunks = chunks == null ? List.of() : List.copyOf(chunks);
        rejected = rejected == null ? List.of() : List.copyOf(rejected);
    }

    public RetrievalOutcome(List<RetrievedChunkDetail> chunks,
                            List<RejectedChunk> rejected,
                            boolean degraded,
                            RetrievalMode mode,
                            int vectorCandidates,
                            int keywordCandidates) {
        this(chunks, rejected, degraded, mode, vectorCandidates, keywordCandidates, null);
    }
}
