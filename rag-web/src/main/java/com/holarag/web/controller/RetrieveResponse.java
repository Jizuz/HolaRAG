package com.holarag.web.controller;

import com.holarag.core.retrieval.RetrievedChunkDetail;

import java.util.List;

/**
 * 检索响应。
 *
 * @param chunks   命中分片（正文取自权威源）
 * @param mode     实际生效的召回通路
 * @param degraded 本次检索是否降级
 * @param vectorSource 实际生效的向量通道标识；向量通路未生效时为 null
 */
public record RetrieveResponse(List<RetrievedChunkDetail> chunks,
                               String mode,
                               boolean degraded,
                               String vectorSource) {

    public RetrieveResponse(List<RetrievedChunkDetail> chunks, String mode, boolean degraded) {
        this(chunks, mode, degraded, null);
    }
}
