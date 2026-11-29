package com.holarag.web.ingest;

/**
 * 上传受理结果。
 *
 * @param docId   文档 ID
 * @param status  文档当前状态
 * @param version 文档版本号
 */
public record DocumentUploadResult(String docId, String status, long version) {
}
