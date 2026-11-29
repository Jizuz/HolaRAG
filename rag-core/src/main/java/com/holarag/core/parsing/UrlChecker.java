package com.holarag.core.parsing;

/**
 * URL 校验抽象。
 *
 * <p>抽出接口是为了让「抓取」与「地址校验」解耦：抓取只依赖本接口，
 * 生产实现是 {@link SsrfGuard}（协议白名单 + 内网地址拦截），
 * 测试可替换为可控实现，从而不依赖真实 DNS 与公网可达性。
 */
public interface UrlChecker {

    /**
     * 校验目标 URL。
     *
     * @throws ParseException 校验不通过
     */
    ResolvedTarget check(String url);

    /**
     * 校验重定向目标——<b>每一次重定向都必须重新校验</b>，
     * 不能因为首跳已通过就放行后续跳转（design D10）。
     */
    default ResolvedTarget checkRedirect(String url) {
        return check(url);
    }
}
