package com.holarag.core.keyword;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 关键词通路强制租户条件（红阶段，任务 3.3）。
 *
 * <p>缺少租户条件的查询会被拒绝，**不向 ES 发起无过滤的宽查询**——
 * 那种查询会把整个索引扫一遍，足以拖垮集群（README §7.2 第 8 项）。
 */
class EsKeywordIndexTenantGuardTest {

    /**
     * 只需要走到「构造查询」这一步的索引实例：客户端留空即可——
     * 守卫必须在<b>发起请求之前</b>生效。
     */
    private final EsKeywordIndex index = new EsKeywordIndex(null, "test_index");

    @Test
    @DisplayName("缺少租户条件的召回被拒绝")
    void missingTenantConditionIsRejected() {
        assertThatThrownBy(() -> index.search("制度", 10, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("租户");

        assertThatThrownBy(() -> index.search("制度", 10, Map.of("biz_domain", "hr")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("租户");
    }

    @Test
    @DisplayName("携带租户条件时守卫放行——后续才是真正的查询执行")
    void tenantConditionPassesTheGuard() {
        // 只验证守卫放行：真正的查询需要 ES，交给集成测试
        assertThatCode(() -> {
            try {
                index.search("制度", 10, Map.of("tenant_id", "tenant-1"));
            } catch (NullPointerException expected) {
                // 客户端为空 → 走到真正的查询构造后才失败，说明守卫已放行
            }
        }).doesNotThrowAnyException();
    }
}
