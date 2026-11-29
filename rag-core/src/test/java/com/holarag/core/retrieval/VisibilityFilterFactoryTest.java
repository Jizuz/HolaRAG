package com.holarag.core.retrieval;

import com.holarag.core.auth.Visibility;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 可见范围 → 过滤条件测试（TDD 红阶段，任务 2.1）。
 *
 * <p>过滤条件<b>只有这一个构造点</b>：两路召回共用同一份 Map，
 * 结构上杜绝「一路漏过滤」。另外两条硬规则：
 * <ul>
 *   <li>空集合不产出条件（空数组表达「无限制」，会让无权分片进候选池，
 *       该场景由回表校验兜底）；</li>
 *   <li>调用方传入的权限标签不进入过滤条件——过滤只认服务端算出的可见范围。</li>
 * </ul>
 */
class VisibilityFilterFactoryTest {

    private final VisibilityFilterFactory factory = new VisibilityFilterFactory();

    @Test
    @DisplayName("租户为单值精确匹配")
    void tenantIsSingleValue() {
        Map<String, Object> filter = factory.build(new Visibility(
                "user-1", "tenant-1", Set.of("hr"), Set.of("tag-a"), Set.of("group-a")));

        assertThat(filter).containsEntry("tenant_id", "tenant-1");
    }

    @Test
    @DisplayName("业务域、权限标签、授权组为集合（任一命中语义）")
    void multiValueFieldsAreCollections() {
        Map<String, Object> filter = factory.build(new Visibility(
                "user-1", "tenant-1", Set.of("hr", "finance"), Set.of("tag-a", "tag-b"),
                Set.of("group-a", "group-b")));

        assertThat(filter.get("biz_domain")).isInstanceOf(java.util.Collection.class);
        assertThat(filter.get("permission_tag")).isInstanceOf(java.util.Collection.class);
        assertThat(filter.get("acl_group")).isInstanceOf(java.util.Collection.class);
        assertThat((java.util.Collection<String>) filter.get("permission_tag"))
                .containsExactlyInAnyOrder("tag-a", "tag-b");
    }

    @Test
    @DisplayName("空集合不产出该过滤条件——交由回表校验兜底")
    void emptySetsProduceNoCondition() {
        Map<String, Object> filter = factory.build(new Visibility(
                "user-1", "tenant-1", Set.of(), Set.of(), Set.of()));

        assertThat(filter).containsOnlyKeys("tenant_id");
    }

    @Test
    @DisplayName("可见范围为空时不产出任何条件")
    void emptyVisibilityProducesNoCondition() {
        Map<String, Object> filter = factory.build(Visibility.none(null));

        assertThat(filter).isEmpty();
    }

    @Test
    @DisplayName("租户为空时不产出租户条件")
    void blankTenantProducesNoCondition() {
        Map<String, Object> filter = factory.build(new Visibility(
                "user-1", "  ", Set.of("hr"), Set.of(), Set.of()));

        assertThat(filter).doesNotContainKey("tenant_id");
    }
}
