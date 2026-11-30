package com.holarag.web.admin;

/**
 * 管理写操作的受理结果。
 *
 * @param docId   文档 ID
 * @param status  受理后的文档状态
 * @param version 受理后的版本号
 */
public record DocumentActionResponse(String docId, String status, long version) {
}
