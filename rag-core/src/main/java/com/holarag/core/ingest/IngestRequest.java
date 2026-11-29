package com.holarag.core.ingest;

import com.holarag.core.chunking.ChunkerContext;
import com.holarag.core.parsing.DocumentSource;
import com.holarag.core.parsing.ParseContext;

/**
 * 入库请求。
 *
 * @param docId        文档 ID
 * @param version      文档版本号（写入 {@code doc_chunk.version}）
 * @param docType      文档类型（决定解析器与分块策略的路由）
 * @param source       文档输入源
 * @param parseContext 解析上下文（页数 / 单元格 / 内容字节上限）
 * @param chunkerContext 分块上下文（租户 / 业务域 / 权限字段 / 切分参数）
 */
public record IngestRequest(String docId,
                             long version,
                             String docType,
                             DocumentSource source,
                             ParseContext parseContext,
                             ChunkerContext chunkerContext) {
}
