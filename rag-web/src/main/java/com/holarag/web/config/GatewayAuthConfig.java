package com.holarag.web.config;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.JdbcAclRepository;
import com.holarag.web.security.GatewayAuthFilter;
import com.holarag.web.security.GatewayAuthProperties;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 网关鉴权装配。
 *
 * <p>过滤器注册在最前（{@code HIGHEST_PRECEDENCE + 10}），确保任何业务处理之前
 * 先完成来源与身份校验。
 */
@Configuration
@EnableConfigurationProperties(GatewayAuthProperties.class)
public class GatewayAuthConfig {

    /**
     * 授权数据读取（{@code acl_user_group} / {@code acl_group}）。
     */
    @Bean
    public AclRepository aclRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcAclRepository(jdbcTemplate);
    }

    /**
     * 身份 → 可见范围解析器。
     */
    @Bean
    public GatewayIdentityResolver gatewayIdentityResolver(AclRepository aclRepository) {
        return new GatewayIdentityResolver(aclRepository);
    }

    /**
     * 网关鉴权过滤器。
     */
    @Bean
    public GatewayAuthFilter gatewayAuthFilter(GatewayAuthProperties properties) {
        return new GatewayAuthFilter(properties);
    }

    /**
     * 过滤器注册：早于业务过滤器执行。
     */
    @Bean
    public FilterRegistrationBean<GatewayAuthFilter> gatewayAuthFilterRegistration(
            GatewayAuthFilter filter) {
        FilterRegistrationBean<GatewayAuthFilter> registration =
                new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns("/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
