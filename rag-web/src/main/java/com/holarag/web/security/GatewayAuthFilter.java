package com.holarag.web.security;

import com.holarag.core.auth.GatewayIdentity;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.PathContainer;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Agent 网关鉴权过滤器（README §7.1.1，与 DubheHub / mcp-servers 同构）。
 *
 * <p>三道闸门，顺序不可换：
 * <ol>
 *   <li><b>网关共享凭证</b>（{@code X-MCP-Token}）——只证明「请求来自网关」，
 *       不携带用户语义；启用校验但未配置凭证时<b>全量拒绝</b>；</li>
 *   <li><b>最终用户身份</b>（{@code X-User-Id}）——网关注入并覆盖同名外部头，
 *       缺失即拒绝，<b>不降级为无差别访问</b>；</li>
 *   <li><b>功能 scope</b>（{@code X-User-Scopes}）——仅作为可见范围的输入之一，
 *       <b>不直接当作数据权限</b>（数据可见范围由授权映射计算）。</li>
 * </ol>
 *
 * <p>本过滤器只做「来源与身份」校验，<b>不查库</b>：数据可见范围由
 * {@code GatewayIdentityResolver} 按需解析，避免每个请求都打数据库。
 */
public class GatewayAuthFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(GatewayAuthFilter.class);

    /** 网关共享凭证头。 */
    public static final String HEADER_MCP_TOKEN = "X-MCP-Token";

    /** 最终用户身份头（网关注入）。 */
    public static final String HEADER_USER_ID = "X-User-Id";

    /** 功能 scope 头（网关注入）。 */
    public static final String HEADER_USER_SCOPES = "X-User-Scopes";

    /** 请求属性名：已解析的身份。 */
    public static final String ATTRIBUTE_IDENTITY = "hola.gateway.identity";

    private final GatewayAuthProperties properties;
    private final List<PathPattern> protectedPatterns;
    private final List<PathPattern> permitPatterns;

    public GatewayAuthFilter(GatewayAuthProperties properties) {
        this.properties = properties;
        PathPatternParser parser = new PathPatternParser();
        this.protectedPatterns = compile(parser, properties.getProtectedPaths());
        this.permitPatterns = compile(parser, properties.getPermitPaths());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!isProtected(request)) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!properties.isEnabled()) {
            // 显式关闭校验（仅限本地开发）；生产配置默认启用
            filterChain.doFilter(request, response);
            return;
        }

        // ① 网关来源凭证
        String presented = request.getHeader(HEADER_MCP_TOKEN);
        String configured = properties.getToken();
        if (configured == null || configured.isBlank()) {
            // fail-safe：启用校验却没配凭证 → 全拒
            log.error("[GatewayAuth] 网关凭证未配置，拒绝全部受保护请求 path={}",
                    request.getRequestURI());
            reject(response);
            return;
        }
        if (presented == null || !constantTimeEquals(configured, presented)) {
            log.warn("[GatewayAuth] 网关凭证校验失败 path={}", request.getRequestURI());
            reject(response);
            return;
        }

        // ② 最终用户身份
        String userId = request.getHeader(HEADER_USER_ID);
        if (userId == null || userId.isBlank()) {
            log.warn("[GatewayAuth] 缺少最终用户身份头 path={}", request.getRequestURI());
            reject(response);
            return;
        }

        // ③ 功能 scope（仅作输入，不作权限）
        Set<String> scopes = parseScopes(request.getHeader(HEADER_USER_SCOPES));
        request.setAttribute(ATTRIBUTE_IDENTITY, new GatewayIdentity(userId.trim(), scopes));

        filterChain.doFilter(request, response);
    }

    /**
     * 是否为受保护路径（豁免路径优先）。
     */
    private boolean isProtected(HttpServletRequest request) {
        PathContainer path = PathContainer.parsePath(request.getRequestURI());
        for (PathPattern permit : permitPatterns) {
            if (permit.matches(path)) {
                return false;
            }
        }
        for (PathPattern protectedPattern : protectedPatterns) {
            if (protectedPattern.matches(path)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 拒绝响应：只给错误码与公开说明，不含堆栈、内部类名与凭证明文。
     */
    private void reject(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"code\":\"UNAUTHORIZED\",\"message\":\"身份校验失败\"}");
    }

    /**
     * 解析 scope 头：逗号分隔。
     */
    private static Set<String> parseScopes(String header) {
        if (header == null || header.isBlank()) {
            return Set.of();
        }
        Set<String> scopes = new LinkedHashSet<>();
        for (String scope : Arrays.asList(header.split(","))) {
            String trimmed = scope.trim();
            if (!trimmed.isEmpty()) {
                scopes.add(trimmed);
            }
        }
        return scopes;
    }

    /**
     * 常量时间比较，避免按前缀长度试探凭证。
     */
    private static boolean constantTimeEquals(String expected, String actual) {
        return java.security.MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                actual.getBytes(StandardCharsets.UTF_8));
    }

    private static List<PathPattern> compile(PathPatternParser parser, List<String> patterns) {
        if (patterns == null) {
            return List.of();
        }
        return patterns.stream()
                .filter(pattern -> pattern != null && !pattern.isBlank())
                .map(parser::parse)
                .toList();
    }
}
