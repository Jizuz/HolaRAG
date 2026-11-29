package com.holarag.core.retrieval;

import com.holarag.core.auth.Visibility;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 可见范围 → 检索过滤条件。
 *
 * <p><b>过滤条件只有这一个构造点</b>：向量通路与关键词通路共用同一份
 * {@code Map<String, Object>}，从结构上杜绝「一路漏过滤」——
 * 漏过滤的后果是无权分片进入候选池并挤占名额，表现为召回率断崖下跌而非报错。
 *
 * <p><b>空集合不产出条件</b>：向量库的 {@code terms} 用空数组表达的是「无限制」，
 * 会让无权分片进候选池；该场景由回表校验兜底剔除（与 ES 适配器既有约定一致）。
 */
public class VisibilityFilterFactory {

    /** 过滤字段名：与 ES 索引 mapping、Qdrant payload 完全同名同义。 */
    public static final String FIELD_TENANT_ID = "tenant_id";
    public static final String FIELD_BIZ_DOMAIN = "biz_domain";
    public static final String FIELD_PERMISSION_TAG = "permission_tag";
    public static final String FIELD_ACL_GROUP = "acl_group";

    /**
     * 构造过滤条件。
     *
     * @param visibility 服务端解析出的可见范围（不可为 null）
     * @return 两路共用的过滤条件
     */
    public Map<String, Object> build(Visibility visibility) {
        Map<String, Object> filter = new LinkedHashMap<>();
        if (visibility == null) {
            return filter;
        }
        if (visibility.tenantId() != null && !visibility.tenantId().isBlank()) {
            filter.put(FIELD_TENANT_ID, visibility.tenantId());
        }
        putIfPresent(filter, FIELD_BIZ_DOMAIN, visibility.bizDomains());
        putIfPresent(filter, FIELD_PERMISSION_TAG, visibility.permissionTags());
        putIfPresent(filter, FIELD_ACL_GROUP, visibility.aclGroups());
        return filter;
    }

    private static void putIfPresent(Map<String, Object> filter, String field,
                                     Collection<String> values) {
        if (values == null || values.isEmpty()) {
            return;
        }
        filter.put(field, values);
    }
}
