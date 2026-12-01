package com.holarag.core.auth;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 网关身份 → 可见范围解析器。
 *
 * <p><b>可见范围完全由数据推导</b>：用户 → 授权组映射 → 组携带的业务域与权限标签。
 * scope 只能<b>收窄</b>，不能扩大——否则「有某域读权限」就等价于
 * 「能读该域全部文档」，构成越权（README §7.1 权限模型）。
 *
 * <p><b>租户取自授权映射</b>（{@code acl_user_group.tenant_id}），
 * 不采信调用方指定；调用方显式指定的租户必须落在其映射内。
 */
public class GatewayIdentityResolver {

    private static final Logger log = LoggerFactory.getLogger(GatewayIdentityResolver.class);

    /** 业务域 scope 前缀：{@code kb:{bizDomain}:{action}}。 */
    public static final String KB_SCOPE_PREFIX = "kb:";

    private final AclRepository aclRepository;

    public GatewayIdentityResolver(AclRepository aclRepository) {
        this.aclRepository = aclRepository;
    }

    /**
     * 解析可见范围。
     *
     * @param identity 网关注入的身份
     * @return 可见范围；用户在系统中无有效授权时返回空范围
     * @throws IdentityResolutionException 租户归属存在歧义或指定了不属于该用户的租户
     */
    public Visibility resolve(GatewayIdentity identity) {
        if (identity == null || identity.userId() == null || identity.userId().isBlank()) {
            throw new IdentityResolutionException("身份为空");
        }
        List<UserGroupBinding> bindings = aclRepository.findUserGroups(identity.userId());
        if (bindings.isEmpty()) {
            // 无授权映射 → 可见范围为空（恒不命中任何内容），不降级为全库
            return Visibility.none(null);
        }

        Set<String> tenants = new LinkedHashSet<>();
        Set<String> groupIds = new LinkedHashSet<>();
        for (UserGroupBinding binding : bindings) {
            tenants.add(binding.tenantId());
            groupIds.add(binding.groupId());
        }

        String tenantId = resolveTenant(identity, tenants);
        Set<String> groupDomains = aclRepository.findGroupBizDomains(groupIds);
        Set<String> groupTags = aclRepository.findGroupPermissionTags(groupIds);

        Set<String> scopedDomains = scopeDomains(identity.scopes());
        Set<String> bizDomains = scopedDomains.isEmpty()
                ? groupDomains
                : intersection(groupDomains, scopedDomains);

        log.debug("[IdentityResolver] 可见范围解析完成 userId={} tenant={} domains={} groups={}",
                identity.userId(), tenantId, bizDomains, groupIds);
        return new Visibility(identity.userId(), tenantId, bizDomains, groupTags, groupIds);
    }

    /**
     * 租户归属：显式指定必须命中授权映射；未指定时要求映射落在单一租户。
     */
    private static String resolveTenant(GatewayIdentity identity, Set<String> tenants) {
        Optional<String> explicit = identity.explicitTenant();
        if (explicit.isPresent()) {
            if (!tenants.contains(explicit.get())) {
                throw new IdentityResolutionException("指定的租户不属于当前用户");
            }
            return explicit.get();
        }
        if (tenants.size() > 1) {
            throw new IdentityResolutionException("用户跨多个租户，需显式限定租户");
        }
        return tenants.iterator().next();
    }

    /**
     * 从 scope 中解析业务域：{@code kb:{bizDomain}:{action}}。
     *
     * <p><b>业务域段为通配（{@code *}）时不收窄</b>：{@code kb:*:read} 表示
     * 「全部业务域」，与网关数据面的 claim 通配语义一致
     * （{@code scope_authz.scope_matches}：claim 段 {@code *} 匹配任意期望段）。
     * 若把 {@code *} 当字面域处理，与授权组求交后得到空集——
     * 用户拿着最宽的令牌反而什么都看不到。
     *
     * @return 需要收窄的业务域；空集表示不收窄（以授权映射为准）
     */
    private static Set<String> scopeDomains(Set<String> scopes) {
        Set<String> domains = new LinkedHashSet<>();
        for (String scope : scopes) {
            if (scope == null || !scope.startsWith(KB_SCOPE_PREFIX)) {
                continue;
            }
            String remainder = scope.substring(KB_SCOPE_PREFIX.length());
            int separator = remainder.lastIndexOf(':');
            if (separator <= 0) {
                continue;
            }
            String domain = remainder.substring(0, separator).trim();
            if (domain.isEmpty()) {
                continue;
            }
            if ("*".equals(domain)) {
                // 通配 = 全部业务域 → 不收窄（空集是「不收窄」的既有约定）
                return Set.of();
            }
            domains.add(domain);
        }
        return domains;
    }

    private static Set<String> intersection(Set<String> left, Set<String> right) {
        Set<String> result = new LinkedHashSet<>();
        for (String value : left) {
            if (right.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }
}
