package com.holarag.web.controller;

/**
 * 检索请求。
 *
 * @param query 查询词
 * @param topK  返回条数（缺省用配置默认值，超过上限会被裁剪）
 */
public record RetrieveRequest(String query, Integer topK) {
}
