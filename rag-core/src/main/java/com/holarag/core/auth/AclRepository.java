package com.holarag.core.auth;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * 授权数据读取（{@code acl_user_group` / `acl_group`）。
 *
 * <p>抽出接口是为了让「可见范围计算」不依赖具体存储，
 * 也便于用内存替身测试权限语义（授权模型比存储更值得被测）。
 */
public interface AclRepository {

    /**
     * 用户的有效授权组绑定。
     *
     * @param userId 用户 ID
     * @return 绑定列表（含租户）；无绑定时返回空列表
     */
    List<UserGroupBinding> findUserGroups(String userId);

    /**
     * 授权组覆盖的业务域集合。
     */
    Set<String> findGroupBizDomains(Collection<String> groupIds);

    /**
     * 授权组覆盖的权限标签集合（组内 AND、组间 OR）。
     */
    Set<String> findGroupPermissionTags(Collection<String> groupIds);
}
