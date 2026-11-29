package com.holarag.core.auth;

import java.util.List;
import java.util.Set;

/**
 * 用户的可见范围（由服务端从身份上下文解析得出）。
 *
 * <p><b>客户端不得传入此对象</b>——它只能由服务端依据身份头与权限表计算。
 *
 * @param userId         用户 ID
 * @param tenantId       租户 ID
 * @param bizDomains     可见业务域
 * @param permissionTags 可见权限标签（OR 语义）
 * @param aclGroups      可见授权组（组间 OR）
 */
public record Visibility(String userId,
                         String tenantId,
                         Set<String> bizDomains,
                         Set<String> permissionTags,
                         Set<String> aclGroups) {

    /** 空可见范围：用于「身份缺失」场景，恒不命中任何内容。 */
    public static Visibility none(String tenantId) {
        return new Visibility(null, tenantId, Set.of(), Set.of(), Set.of());
    }

    /** 是否为空可见范围。 */
    public boolean isEmpty() {
        return bizDomains.isEmpty() && permissionTags.isEmpty() && aclGroups.isEmpty();
    }
}
