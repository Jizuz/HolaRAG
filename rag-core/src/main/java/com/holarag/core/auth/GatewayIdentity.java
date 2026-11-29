package com.holarag.core.auth;

import java.util.Optional;
import java.util.Set;

/**
 * 网关注入的最终用户身份。
 *
 * <p><b>只由服务端从网关注入的身份头构造</b>——客户端在业务参数里自称的身份
 * 不作数（README §7.1.1）。
 *
 * @param userId 最终用户 ID（网关注入，外部伪造无效）
 * @param scopes 功能 scope 集合，如 {@code kb:hr:read}
 */
public record GatewayIdentity(String userId, Set<String> scopes) {

    /** 租户 scope 前缀：{@code tenant:{tenantId}}。 */
    public static final String TENANT_SCOPE_PREFIX = "tenant:";

    public GatewayIdentity {
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
    }

    /**
     * 从 scope 中解析出显式指定的租户。
     *
     * <p>多租户用户必须显式限定租户；scope 未携带租户时，
     * 由服务端依据授权映射判定（唯一租户可自动确定，多租户则拒绝）。
     */
    public Optional<String> explicitTenant() {
        return scopes.stream()
                .filter(scope -> scope != null && scope.startsWith(TENANT_SCOPE_PREFIX))
                .map(scope -> scope.substring(TENANT_SCOPE_PREFIX.length()).trim())
                .filter(tenant -> !tenant.isEmpty())
                .findFirst();
    }
}
