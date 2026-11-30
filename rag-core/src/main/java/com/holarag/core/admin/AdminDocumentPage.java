package com.holarag.core.admin;

import java.util.List;

/**
 * 管理面列表的一页。
 *
 * @param total 命中总数（不是当前页条数）
 * @param items 当前页文档
 */
public record AdminDocumentPage(long total, List<AdminDocument> items) {

    public AdminDocumentPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
