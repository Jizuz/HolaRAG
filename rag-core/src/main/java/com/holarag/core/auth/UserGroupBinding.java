package com.holarag.core.auth;

/**
 * 用户 → 授权组的绑定关系。
 *
 * @param groupId  授权组 ID
 * @param tenantId 该绑定所属租户（<b>租户的权威来源</b>，不采信调用方指定）
 */
public record UserGroupBinding(String groupId, String tenantId) {
}
