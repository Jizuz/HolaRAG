package com.holarag.core.auth;

/**
 * 身份解析失败。
 *
 * <p>典型场景：用户跨多个租户而请求未限定租户、请求显式指定了不属于该用户的租户。
 * 这类情况<b>拒绝</b>而非降级——自行挑一个租户等于替调用方做授权决定。
 */
public class IdentityResolutionException extends RuntimeException {

    public IdentityResolutionException(String message) {
        super(message);
    }
}
