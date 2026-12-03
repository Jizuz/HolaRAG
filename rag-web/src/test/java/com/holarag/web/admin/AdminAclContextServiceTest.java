package com.holarag.web.admin;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 可见范围上下文编排测试（TDD 红阶段，任务 1.2）。
 *
 * <p>要点：可见范围<b>完全由授权映射推导</b>；scope 只能收窄；
 * 返回集合按稳定顺序输出。
 */
class AdminAclContextServiceTest {

    @Test
    @DisplayName("可见业务域与授权组来自授权映射，且按稳定顺序输出")
    void resolvesFromAclMapping() {
        AdminAclContextService service = new AdminAclContextService(
                new GatewayIdentityResolver(new StubAclRepository()));

        // 不带 scope → 不收窄，可见域即授权映射推导出的全集
        AdminAclContext context = service.resolve(new GatewayIdentity("user-1", Set.of()));

        assertThat(context.tenantId()).isEqualTo("tenant-1");
        assertThat(context.bizDomains()).containsExactly("cardio_health", "hr");
        assertThat(context.aclGroups()).containsExactly("g_a", "g_b");
        assertThat(context.permissionTags()).containsExactly("tag-a");
    }

    @Test
    @DisplayName("scope 只能收窄可见业务域")
    void scopeNarrowsDomains() {
        AdminAclContextService service = new AdminAclContextService(
                new GatewayIdentityResolver(new StubAclRepository()));

        AdminAclContext context = service.resolve(
                new GatewayIdentity("user-1", Set.of("kb:hr:write")));

        assertThat(context.bizDomains()).containsExactly("hr");
    }

    /** 测试替身：用户属于 g_a / g_b 两个组，组覆盖 cardio_health 与 hr 两个域。 */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of(new UserGroupBinding("g_b", "tenant-1"),
                    new UserGroupBinding("g_a", "tenant-1"));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return Set.of("hr", "cardio_health");
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of("tag-a");
        }
    }
}
