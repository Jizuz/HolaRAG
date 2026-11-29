package com.holarag.web.controller;

/**
 * 检索请求。
 *
 * @param query     查询词
 * @param topK      返回条数（缺省用配置默认值，超过上限会被裁剪）
 * @param bizDomain 业务域<b>收窄条件</b>（可选）：与按身份算出的可见域求交集，
 *                  <b>只能收窄、不能扩大</b>；不在可见范围内时返回 400
 */
public record RetrieveRequest(String query, Integer topK, String bizDomain) {

    public RetrieveRequest(String query, Integer topK) {
        this(query, topK, null);
    }
}
