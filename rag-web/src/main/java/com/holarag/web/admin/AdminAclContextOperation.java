package com.holarag.web.admin;

import com.holarag.core.auth.GatewayIdentity;

/**
 * 管理面可见范围上下文的查询能力（接口化，便于用替身测试）。
 */
public interface AdminAclContextOperation {

    /**
     * 解析调用方的可见范围上下文。
     *
     * @param identity 网关注入的身份
     * @return 可见业务域、授权组、租户与权限标签
     */
    AdminAclContext resolve(GatewayIdentity identity);
}
