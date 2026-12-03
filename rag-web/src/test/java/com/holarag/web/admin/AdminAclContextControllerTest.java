package com.holarag.web.admin;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.web.security.GatewayAuthFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 管理面可见范围上下文接口测试（TDD 红阶段，任务 1.1）。
 *
 * <p>契约要点：只返回<b>调用方自己可见</b>的业务域与授权组；
 * 缺身份一律 401 且不进入业务处理（不降级为匿名可读）。
 */
class AdminAclContextControllerTest {

    private StubAclContextOperation operation;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        operation = new StubAclContextOperation();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new AdminAclContextController(operation)).build();
    }

    @Test
    @DisplayName("有身份时返回可见业务域、授权组、租户与权限标签")
    void returnsVisibleContext() throws Exception {
        mockMvc.perform(get("/api/v1/admin/acl-context")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY,
                                new GatewayIdentity("user-1", Set.of("kb:hr:write"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tenantId").value("tenant-1"))
                .andExpect(jsonPath("$.bizDomains").isArray())
                .andExpect(jsonPath("$.bizDomains[0]").value("hr"))
                .andExpect(jsonPath("$.aclGroups[0]").value("g_e2e"))
                .andExpect(jsonPath("$.permissionTags[0]").value("tag-a"));

        assertThat(operation.invocations()).hasSize(1);
    }

    @Test
    @DisplayName("缺少网关身份时返回 401 且不进入业务处理")
    void missingIdentityRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/acl-context"))
                .andExpect(status().isUnauthorized());

        assertThat(operation.invocations()).isEmpty();
    }

    /** 测试替身：记录调用并返回固定可见范围。 */
    static final class StubAclContextOperation implements AdminAclContextOperation {

        private final List<String> invocations = new ArrayList<>();

        @Override
        public AdminAclContext resolve(GatewayIdentity identity) {
            invocations.add(identity.userId());
            return new AdminAclContext("tenant-1",
                    List.of("hr"),
                    List.of("g_e2e"),
                    List.of("tag-a"));
        }

        List<String> invocations() {
            return invocations;
        }
    }
}
