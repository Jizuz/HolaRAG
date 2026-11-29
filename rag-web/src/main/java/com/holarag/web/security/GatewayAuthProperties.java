package com.holarag.web.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 网关鉴权配置（README §7.1.1）。
 *
 * <p>与 mcp-servers 同款语义：{@code enabled=true} 且 {@code token} 为空时
 * <b>全量拒绝</b>——宁可拒绝全部，也不能因「没配凭证」把接口裸奔出去。
 */
@ConfigurationProperties(prefix = "mcp.gateway-auth")
public class GatewayAuthProperties {

    /** 是否启用网关凭证校验。关闭时不做来源校验（仅限本地开发）。 */
    private boolean enabled = true;

    /** 网关共享凭证（与 DubheHub / mcp-servers 同源）。 */
    private String token = "";

    /** 受保护路径（Ant 风格），命中即强制网关校验。 */
    private List<String> protectedPaths = List.of("/api/**");

    /** 豁免路径（Ant 风格），优先级高于受保护路径。 */
    private List<String> permitPaths =
            List.of("/actuator/**", "/health", "/liveness", "/readiness");

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }

    public List<String> getProtectedPaths() {
        return protectedPaths;
    }

    public void setProtectedPaths(List<String> protectedPaths) {
        this.protectedPaths = protectedPaths;
    }

    public List<String> getPermitPaths() {
        return permitPaths;
    }

    public void setPermitPaths(List<String> permitPaths) {
        this.permitPaths = permitPaths;
    }
}
