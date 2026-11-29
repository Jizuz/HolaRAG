package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;

import java.util.List;

/**
 * 分块策略抽象。
 *
 * <p>实现方只需关心「正文 → 分片」，权限与租户上下文由 {@link ChunkerContext} 提供，
 * 由框架统一注入到产出的分片上——避免各策略各自拼装权限字段导致遗漏
 * （缺 {@code tenant_id} 或 {@code acl_group} 的分片无法参与权限过滤）。
 */
public interface Chunker {

    /**
     * 将文档切分为分片。
     *
     * @param document 已解析并清洗的文档
     * @param context  分块上下文（含租户、业务域、权限与切分参数）
     * @return 分片列表；文档无内容时返回空列表
     */
    List<Chunk> split(ParsedDocument document, ChunkerContext context);

    /**
     * 该策略支持的文档类型。
     *
     * <p>返回 {@code "*"} 表示通用策略（兜底）。
     */
    String getSupportDocType();

    /**
     * 策略名称，落库到 {@code doc_chunk.chunk_strategy}，用于区分分片来源策略。
     */
    String getStrategyName();
}
