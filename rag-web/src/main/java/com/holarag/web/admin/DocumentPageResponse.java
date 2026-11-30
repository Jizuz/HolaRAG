package com.holarag.web.admin;

import java.util.List;

/**
 * 分页响应。
 *
 * @param total 命中总数
 * @param page  当前页码（从 1 开始）
 * @param size  每页条数
 * @param items 当前页条目
 */
public record DocumentPageResponse(long total, int page, int size, List<DocumentSummary> items) {
}
