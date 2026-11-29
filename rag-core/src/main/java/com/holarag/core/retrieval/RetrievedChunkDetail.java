package com.holarag.core.retrieval;

/**
 * 回表校验后的分片（返回给调用方的形态）。
 *
 * @param chunkId     分片 ID
 * @param docId       文档 ID
 * @param content     分片正文（<b>取自权威源</b>）
 * @param headingPath 章节路径
 * @param score       融合分值
 */
public record RetrievedChunkDetail(String chunkId,
                                   String docId,
                                   String content,
                                   String headingPath,
                                   double score) {
}
