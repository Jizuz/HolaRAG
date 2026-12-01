package com.holarag.core.auth;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 网关身份解析器测试（TDD 红阶段，任务 1.3）。
 *
 * <p>可见范围必须**完全由数据推导**：用户 → 授权组映射 → 组携带的业务域与权限标签。
 * 客户端（乃至 scope 字符串）只能**收窄**，不能扩大——否则「有 hr 域读权限」
 * 就等价于「能读 hr 域全部文档」，构成越权。
 */
class GatewayIdentityResolverTest {

    @Test
    @DisplayName("无任何授权映射时可见范围为空")
    void noBindingMeansEmptyVisibility() {
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(new StubAclRepository(Map.of()));

        Visibility visibility = resolver.resolve(new GatewayIdentity("user-1", Set.of()));

        assertThat(visibility.bizDomains()).isEmpty();
        assertThat(visibility.permissionTags()).isEmpty();
        assertThat(visibility.aclGroups()).isEmpty();
    }

    @Test
    @DisplayName("多个授权组的业务域与权限标签取并集")
    void multipleGroupsAreUnioned() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of("tag-a")),
                "group-b", new GroupView("tenant-1", "finance", Set.of("tag-b"))));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        Visibility visibility = resolver.resolve(new GatewayIdentity("user-1", Set.of()));

        assertThat(visibility.tenantId()).isEqualTo("tenant-1");
        assertThat(visibility.bizDomains()).containsExactlyInAnyOrder("hr", "finance");
        assertThat(visibility.permissionTags()).containsExactlyInAnyOrder("tag-a", "tag-b");
        assertThat(visibility.aclGroups()).containsExactlyInAnyOrder("group-a", "group-b");
    }

    @Test
    @DisplayName("授权映射跨多个租户且未限定租户时拒绝——不自行挑一个租户")
    void ambiguousTenantIsRejected() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of()),
                "group-b", new GroupView("tenant-2", "finance", Set.of())));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        assertThatThrownBy(() -> resolver.resolve(new GatewayIdentity("user-1", Set.of())))
                .isInstanceOf(IdentityResolutionException.class);
    }

    @Test
    @DisplayName("显式指定的租户不属于该用户时拒绝")
    void foreignTenantIsRejected() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of())));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        assertThatThrownBy(() -> resolver.resolve(
                new GatewayIdentity("user-1", Set.of("tenant:tenant-9"))))
                .isInstanceOf(IdentityResolutionException.class);
    }

    @Test
    @DisplayName("显式指定的租户与授权映射一致时正常解析")
    void matchingExplicitTenantIsAccepted() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of())));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        Visibility visibility = resolver.resolve(
                new GatewayIdentity("user-1", Set.of("tenant:tenant-1")));

        assertThat(visibility.tenantId()).isEqualTo("tenant-1");
        assertThat(visibility.bizDomains()).containsExactly("hr");
    }

    @Test
    @DisplayName("scope 只能收窄业务域，不能扩大")
    void scopeNarrowsButNeverWidens() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of("tag-a")),
                "group-b", new GroupView("tenant-1", "finance", Set.of("tag-b"))));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        // scope 只声明 hr 域，且声明了一个用户并无权限的 domain
        Visibility visibility = resolver.resolve(new GatewayIdentity("user-1",
                Set.of("kb:hr:read", "kb:secret:read")));

        assertThat(visibility.bizDomains()).containsExactly("hr");
    }

    @Test
    @DisplayName("scope 业务域段为通配时不收窄——与网关的 claim 通配语义一致")
    void wildcardDomainScopeDoesNotNarrow() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of("tag-a")),
                "group-b", new GroupView("tenant-1", "finance", Set.of("tag-b"))));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        // kb:*:write 表示「全部业务域」，不是字面域 "*"——
        // 若按字面处理，与授权组求交后为空集，用户反而什么都看不到
        Visibility visibility = resolver.resolve(new GatewayIdentity("user-1",
                Set.of("kb:*:write")));

        assertThat(visibility.bizDomains()).containsExactlyInAnyOrder("hr", "finance");
    }

    @Test
    @DisplayName("scope 为空时不收窄——以授权映射为准")
    void emptyScopeDoesNotNarrow() {
        StubAclRepository acl = new StubAclRepository(Map.of(
                "group-a", new GroupView("tenant-1", "hr", Set.of("tag-a"))));
        GatewayIdentityResolver resolver = new GatewayIdentityResolver(acl);

        Visibility visibility = resolver.resolve(new GatewayIdentity("user-1", Set.of()));

        assertThat(visibility.bizDomains()).containsExactly("hr");
        assertThat(visibility.permissionTags()).containsExactly("tag-a");
    }

    // ---------- 夹具 ----------

    /**
     * 授权组视图。
     */
    record GroupView(String tenantId, String bizDomain, Set<String> permissionTags) {
    }

    /**
     * 内存版授权仓储：用户 → 组映射由 {@code userGroups} 给出。
     */
    static final class StubAclRepository implements AclRepository {

        private final Map<String, GroupView> groups;

        StubAclRepository(Map<String, GroupView> groups) {
            this.groups = groups;
        }

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            List<UserGroupBinding> bindings = new java.util.ArrayList<>();
            for (Map.Entry<String, GroupView> entry : groups.entrySet()) {
                bindings.add(new UserGroupBinding(entry.getKey(), entry.getValue().tenantId()));
            }
            return bindings;
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            Set<String> domains = new LinkedHashSet<>();
            for (String groupId : groupIds) {
                GroupView view = groups.get(groupId);
                if (view != null && view.bizDomain() != null) {
                    domains.add(view.bizDomain());
                }
            }
            return domains;
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            Set<String> tags = new LinkedHashSet<>();
            for (String groupId : groupIds) {
                GroupView view = groups.get(groupId);
                if (view != null) {
                    tags.addAll(view.permissionTags());
                }
            }
            return tags;
        }
    }
}
