package com.holarag.web.security;

import com.holarag.core.auth.GatewayIdentity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 网关鉴权过滤器测试（TDD 红阶段，任务 1.1）。
 *
 * <p>核心是三条不可退让的边界：
 * <ol>
 *   <li><b>凭证校验启用但未配置凭证 → 全量拒绝</b>（fail-safe），
 *       绝不能因为「没配就放行」把内网接口裸奔出去；</li>
 *   <li><b>身份头缺失 → 拒绝</b>，不降级为无差别访问；</li>
 *   <li><b>只采信网关注入的身份头</b>，业务参数里的自称身份不作数。</li>
 * </ol>
 */
class GatewayAuthFilterTest {

    private static final String TOKEN = "shared-gateway-token";

    @Test
    @DisplayName("网关凭证缺失被拒绝")
    void missingTokenRejected() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/api/v1/documents", null, "user-1"), response, chain());

        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("网关凭证与配置不一致被拒绝")
    void wrongTokenRejected() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/api/v1/documents", "wrong-token", "user-1"), response, chain());

        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("启用校验但未配置凭证时全量拒绝——不因缺配置而放行")
    void unconfiguredTokenFailsSafe() throws Exception {
        GatewayAuthFilter filter = filter(token(""));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/api/v1/documents", "any-token", "user-1"), response, chain());

        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("凭证通过但身份头缺失被拒绝")
    void missingUserIdRejected() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/api/v1/documents", TOKEN, null), response, chain());

        assertThat(response.getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("凭证与身份齐备时放行，且身份可被下游读取")
    void validRequestPassesAndExposesIdentity() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockHttpServletRequest request =
                request("/api/v1/documents", TOKEN, "user-1");
        request.addHeader(GatewayAuthFilter.HEADER_USER_SCOPES, "kb:hr:read,kb:sales:read");

        filter.doFilter(request, response, chain());

        assertThat(response.getStatus()).isEqualTo(200);
        Object identity = request.getAttribute(GatewayAuthFilter.ATTRIBUTE_IDENTITY);
        assertThat(identity).isInstanceOf(GatewayIdentity.class);
        GatewayIdentity resolved = (GatewayIdentity) identity;
        assertThat(resolved.userId()).isEqualTo("user-1");
        assertThat(resolved.scopes()).containsExactlyInAnyOrder("kb:hr:read", "kb:sales:read");
    }

    @Test
    @DisplayName("受保护路径之外不受网关鉴权约束（探针等）")
    void unprotectedPathPassesWithoutToken() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/actuator/health", null, null), response, chain());

        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test
    @DisplayName("鉴权失败的响应不含堆栈、类名与凭证明文")
    void rejectionResponseLeaksNothing() throws Exception {
        GatewayAuthFilter filter = filter(token(TOKEN));
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request("/api/v1/documents", "wrong-token", "user-1"), response, chain());

        String body = response.getContentAsString();
        assertThat(body).doesNotContain(TOKEN)
                .doesNotContain("wrong-token")
                .doesNotContain("com.holarag")
                .doesNotContain("Exception");
    }

    // ---------- 夹具 ----------

    private static GatewayAuthProperties token(String value) {
        GatewayAuthProperties properties = new GatewayAuthProperties();
        properties.setEnabled(true);
        properties.setToken(value);
        properties.setProtectedPaths(List.of("/api/**"));
        properties.setPermitPaths(List.of("/actuator/**", "/health", "/liveness", "/readiness"));
        return properties;
    }

    private static GatewayAuthFilter filter(GatewayAuthProperties properties) {
        return new GatewayAuthFilter(properties);
    }

    private static MockHttpServletRequest request(String path, String token, String userId) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", path);
        request.setRequestURI(path);
        if (token != null) {
            request.addHeader(GatewayAuthFilter.HEADER_MCP_TOKEN, token);
        }
        if (userId != null) {
            request.addHeader(GatewayAuthFilter.HEADER_USER_ID, userId);
        }
        return request;
    }

    private static jakarta.servlet.FilterChain chain() {
        return (req, res) -> {
        };
    }
}
