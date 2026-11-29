package com.holarag.web.controller;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.auth.Visibility;
import com.holarag.core.retrieval.RejectedChunk;
import com.holarag.core.retrieval.RetrievalMode;
import com.holarag.core.retrieval.RetrievalOperation;
import com.holarag.core.retrieval.RetrievalOutcome;
import com.holarag.core.retrieval.RetrievedChunkDetail;
import com.holarag.web.audit.AuditRecord;
import com.holarag.web.audit.AuditRepository;
import com.holarag.web.audit.RetrievalAuditService;
import com.holarag.web.config.RetrievalProperties;
import com.holarag.web.security.GatewayAuthFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 检索接口测试（TDD 红阶段，任务 3.1）。
 *
 * <p>三条硬规则：
 * <ul>
 *   <li>缺最终用户身份 → 401，<b>绝不降级为全库检索</b>；</li>
 *   <li>topK 受上限保护；</li>
 *   <li>响应只含通过回表校验的内容。</li>
 * </ul>
 */
class RetrieveControllerTest {

    private StubRetrievalOperation retrieval;
    private RecordingAuditRepository audit;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        retrieval = new StubRetrievalOperation();
        audit = new RecordingAuditRepository();
        RetrievalProperties properties = new RetrievalProperties();
        properties.setMaxTopK(20);
        properties.setDefaultTopK(10);
        mockMvc = MockMvcBuilders.standaloneSetup(new RetrieveController(
                retrieval,
                new GatewayIdentityResolver(new StubAclRepository()),
                new RetrievalAuditService(audit),
                properties)).build();
    }

    @Test
    @DisplayName("缺少最终用户身份时拒绝，且不执行检索")
    void missingIdentityRejected() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5}"))
                .andExpect(status().isUnauthorized());

        assertThat(retrieval.calls).isZero();
    }

    @Test
    @DisplayName("查询词为空返回 400")
    void blankQueryRejected() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"  \"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());

        assertThat(retrieval.calls).isZero();
    }

    @Test
    @DisplayName("正常检索返回分片、实际通路与降级标记")
    void retrieveReturnsChunks() throws Exception {
        retrieval.outcome = new RetrievalOutcome(
                List.of(new RetrievedChunkDetail("chunk-1", "doc-1", "正文", "标题", 0.9)),
                List.of(new RejectedChunk("chunk-2", "分片已失效")),
                false, RetrievalMode.BOTH, 2, 2);

        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chunks.length()").value(1))
                .andExpect(jsonPath("$.chunks[0].chunkId").value("chunk-1"))
                .andExpect(jsonPath("$.mode").value("BOTH"))
                .andExpect(jsonPath("$.degraded").value(false));
    }

    @Test
    @DisplayName("topK 超过上限时被裁剪")
    void topKIsClamped() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":9999}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk());

        assertThat(retrieval.lastTopK).isEqualTo(20);
    }

    @Test
    @DisplayName("过滤条件来自服务端可见范围，接口不接收权限标签")
    void filterComesFromServerSideVisibility() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5,\"tenantId\":\"other-tenant\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk());

        assertThat(retrieval.lastVisibility).isNotNull();
        assertThat(retrieval.lastVisibility.tenantId()).isEqualTo("tenant-1");
    }

    @Test
    @DisplayName("检索后写入审计记录，且不含凭证明文")
    void auditWrittenWithoutCredentials() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .header("X-App-Id", "mcp-servers")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk());

        assertThat(audit.records).hasSize(1);
        AuditRecord record = audit.records.get(0);
        assertThat(record.userId()).isEqualTo("user-1");
        assertThat(record.appId()).isEqualTo("mcp-servers");
        assertThat(record.queryHash()).isNotBlank();
        assertThat(record.toString()).doesNotContain("Bearer").doesNotContain("token");
    }

    @Test
    @DisplayName("业务域收窄：可见范围内则收窄后检索")
    void bizDomainNarrowsVisibility() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5,\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk());

        assertThat(retrieval.lastVisibility).isNotNull();
        assertThat(retrieval.lastVisibility.bizDomains()).containsExactly("hr");
    }

    @Test
    @DisplayName("业务域不在可见范围内返回 400——不静默返回空集")
    void bizDomainOutsideVisibilityRejected() throws Exception {
        mockMvc.perform(post("/api/v1/retrieve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"制度\",\"topK\":5,\"bizDomain\":\"secret\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());

        assertThat(retrieval.calls).isZero();
    }

    private static GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    static final class StubRetrievalOperation implements RetrievalOperation {

        private int calls;
        private int lastTopK;
        private Visibility lastVisibility;
        private RetrievalOutcome outcome = new RetrievalOutcome(List.of(), List.of(),
                false, RetrievalMode.BOTH, 0, 0);

        @Override
        public RetrievalOutcome retrieve(String query, int topK, Visibility visibility) {
            calls++;
            lastVisibility = visibility;
            lastTopK = topK;
            lastVisibility = visibility;
            return outcome;
        }
    }

    static final class RecordingAuditRepository implements AuditRepository {

        private final List<AuditRecord> records = new java.util.ArrayList<>();

        @Override
        public void save(AuditRecord record) {
            records.add(record);
        }
    }

    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return "user-1".equals(userId)
                    ? List.of(new UserGroupBinding("group-hr", "tenant-1"))
                    : List.of();
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return new LinkedHashSet<>(List.of("hr"));
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return new LinkedHashSet<>(List.of("tag-a"));
        }
    }
}
