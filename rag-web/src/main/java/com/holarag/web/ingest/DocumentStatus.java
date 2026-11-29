package com.holarag.web.ingest;

/**
 * 文档状态视图。
 *
 * @param docId        文档 ID
 * @param status       当前状态
 * @param statusReason 失败原因（成功时为 null）
 * @param version      版本号
 */
public record DocumentStatus(String docId, String status, String statusReason, long version) {
}
