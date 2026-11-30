package com.holarag.web.admin;

import com.holarag.core.admin.AdminDocument;

/**
 * 文档详情。
 *
 * @param document   文档元数据
 * @param chunkCount 生效分片数
 */
public record AdminDocumentDetail(AdminDocument document, int chunkCount) {
}
