package com.holarag.web.admin;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.Visibility;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 管理面可见范围上下文编排。
 *
 * <p><b>可见范围的唯一来源是授权映射</b>（{@code GatewayIdentityResolver}）：
 * 用户 → 授权组 → 业务域 / 权限标签；scope 只能收窄。
 * 本服务不新增任何数据源，也不接受调用方指定范围——
 * 它只是把服务端算出的范围原样交出去（README §7.1 权限模型）。
 */
public class AdminAclContextService implements AdminAclContextOperation {

    private static final Logger log = LoggerFactory.getLogger(AdminAclContextService.class);

    private final GatewayIdentityResolver identityResolver;

    public AdminAclContextService(GatewayIdentityResolver identityResolver) {
        this.identityResolver = identityResolver;
    }

    @Override
    public AdminAclContext resolve(GatewayIdentity identity) {
        Visibility visibility = identityResolver.resolve(identity);
        log.debug("[AdminAclContext] 可见上下文解析 userId={} tenant={} domains={} groups={}",
                visibility.userId(), visibility.tenantId(),
                visibility.bizDomains(), visibility.aclGroups());
        return new AdminAclContext(visibility.tenantId(),
                sorted(visibility.bizDomains()),
                sorted(visibility.aclGroups()),
                sorted(visibility.permissionTags()));
    }

    /** 排序后输出：集合无序，返回给前端时需要稳定顺序（便于展示与对比）。 */
    private static List<String> sorted(java.util.Collection<String> values) {
        List<String> sorted = new ArrayList<>(values);
        sorted.sort(String::compareTo);
        return List.copyOf(sorted);
    }
}
