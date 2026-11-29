package com.holarag.core.auth;

/**
 * 访问被拒绝。
 *
 * <p>与 {@link IdentityResolutionException} 的区别：前者是「请求本身不合法」
 * （租户歧义、越权业务域），后者是「身份解析不出结果」。两者对调用方都是
 * 拒绝，不做降级。
 */
public class AccessDeniedException extends RuntimeException {

    public AccessDeniedException(String message) {
        super(message);
    }
}
