package com.holarag.web.controller;

import com.holarag.core.retrieval.RetrievedChunkDetail;

import java.util.List;

/**
 * 检索响应。
 *
 * @param chunks   命中分片（正文取自权威源）
 * @param mode     实际生效的召回通路
 * @param degraded 本次检索是否降级
 */
public record RetrieveResponse(List<RetrievedChunkDetail> chunks,
                               String mode,
                               boolean degraded) {
}
