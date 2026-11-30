package com.holarag.web.admin;

/**
 * 管理写操作的结果。
 *
 * <p>返回的是<b>受理结果</b>而非最终结果：写操作把文档推进到新版本并投递事务消息，
 * 解析与索引在消费端异步完成。调用方据此轮询文档状态。
 *
 * @param docId   文档 ID
 * @param status  受理后的文档状态
 * @param version 受理后的版本号
 */
public record AdminActionResult(String docId, String status, long version) {
}
