package com.holarag.web.admin;

import com.holarag.core.admin.AdminDocument;
import com.holarag.core.admin.AdminDocumentPage;
import com.holarag.core.admin.AdminDocumentQuery;
import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.ingest.DocumentOperationConflictException;
import com.holarag.web.security.GatewayAuthFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 知识库管理接口测试（TDD 红阶段，任务 4.1 / 4.3）。
 *
 * <p>错误语义必须精确：<b>401 / 403 / 404 / 409 / 400 各有各的含义</b>，
 * 混用会让后台无法区分「没登录」「没权限」「文档没了」「状态不对」「参数错」。
 */
class DocumentAdminControllerTest {

    private StubAdminOperation operation;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        operation = new StubAdminOperation();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DocumentAdminController(operation)).build();
    }

    @Test
    @DisplayName("缺少网关身份时返回 401 且不进入业务处理")
    void missingIdentityRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/documents/page"))
                .andExpect(status().isUnauthorized());

        assertThat(operation.invocations()).isEmpty();
    }

    @Test
    @DisplayName("页大小超限时返回 400")
    void oversizedPageRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/documents/page").param("size", "500")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());

        assertThat(operation.invocations()).isEmpty();
    }

    @Test
    @DisplayName("页码非法时返回 400")
    void invalidPageRejected() throws Exception {
        mockMvc.perform(get("/api/v1/admin/documents/page").param("page", "0")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("业务域不在可见范围时返回 400")
    void invisibleBizDomainRejected() throws Exception {
        operation.failWith(new AdminBadRequestException("业务域不在可见范围内"));

        mockMvc.perform(get("/api/v1/admin/documents/page").param("bizDomain", "secret")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("缺少写授权时返回 403")
    void missingWriteScopeRejected() throws Exception {
        operation.failWith(new AccessDeniedException("缺少业务域写授权"));

        mockMvc.perform(delete("/api/v1/admin/documents/doc-1")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("身份解析失败时返回 403")
    void identityResolutionFailureRejected() throws Exception {
        operation.failWith(new com.holarag.core.auth.IdentityResolutionException("租户歧义"));

        mockMvc.perform(get("/api/v1/admin/documents/page")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("文档不可见时返回 404")
    void invisibleDocumentRejected() throws Exception {
        operation.failWith(new AdminDocumentNotFoundException("文档不存在"));

        mockMvc.perform(get("/api/v1/admin/documents/doc-1")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("状态冲突时返回 409")
    void stateConflictRejected() throws Exception {
        operation.failWith(new DocumentOperationConflictException("文档状态已变化"));

        mockMvc.perform(post("/api/v1/admin/documents/doc-1/restore")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isConflict());
    }

    @Test
    @DisplayName("错误响应不含堆栈与内部细节")
    void errorBodyHasNoStackTrace() throws Exception {
        operation.failWith(new IllegalStateException("数据库连接串 jdbc:mysql://user:pwd@host/db 异常"));

        mockMvc.perform(get("/api/v1/admin/documents/page")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.message").value("服务内部错误"))
                .andExpect(jsonPath("$.stackTrace").doesNotExist());
    }

    @Test
    @DisplayName("列表：返回总数与条目")
    void pageReturnsItems() throws Exception {
        operation.page = new AdminDocumentPage(1, List.of(document()));

        mockMvc.perform(get("/api/v1/admin/documents/page")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.items[0].docId").value("doc-1"))
                .andExpect(jsonPath("$.items[0].title").value("员工手册"))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"));
    }

    @Test
    @DisplayName("详情：返回元数据与分片统计")
    void detailReturnsDocument() throws Exception {
        operation.detail = new AdminDocumentDetail(document(), 3);

        mockMvc.perform(get("/api/v1/admin/documents/doc-1")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.docId").value("doc-1"))
                .andExpect(jsonPath("$.chunkCount").value(3));
    }

    @Test
    @DisplayName("删除：返回受理结果")
    void deleteReturnsAcceptedResult() throws Exception {
        operation.result = new AdminActionResult("doc-1", "DELETED", 2L);

        mockMvc.perform(delete("/api/v1/admin/documents/doc-1")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.docId").value("doc-1"))
                .andExpect(jsonPath("$.status").value("DELETED"))
                .andExpect(jsonPath("$.version").value(2));
    }

    @Test
    @DisplayName("编辑：接收元数据并返回受理结果")
    void updateAcceptsBody() throws Exception {
        operation.result = new AdminActionResult("doc-1", "PENDING", 2L);

        mockMvc.perform(put("/api/v1/admin/documents/doc-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"title":"新标题","bizDomain":"hr","ownerDept":"人事部",
                                 "permissionTags":["tag-a"],"aclGroups":["group-a"]}
                                """)
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(2));

        assertThat(operation.lastUpdate).isNotNull();
        assertThat(operation.lastUpdate.title()).isEqualTo("新标题");
    }

    @Test
    @DisplayName("恢复与重建索引：返回受理结果")
    void restoreAndReindexReturnAcceptedResult() throws Exception {
        operation.result = new AdminActionResult("doc-1", "PENDING", 3L);

        mockMvc.perform(post("/api/v1/admin/documents/doc-1/restore")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(3));

        mockMvc.perform(post("/api/v1/admin/documents/doc-1/reindex")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.version").value(3));
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:write"));
    }

    private AdminDocument document() {
        return new AdminDocument("doc-1", "员工手册", "text", "hr", "人事部",
                List.of("tag-a"), List.of("group-a"), "ACTIVE", null, 1L, "a".repeat(64),
                3, LocalDateTime.now(), LocalDateTime.now());
    }

    /**
     * 管理面操作替身：记录调用并可指定抛出异常。
     */
    private static final class StubAdminOperation implements DocumentAdminOperation {

        private final List<String> invocations = new java.util.ArrayList<>();
        private RuntimeException failure;
        private AdminDocumentPage page;
        private AdminDocumentDetail detail;
        private AdminActionResult result;
        private AdminDocumentUpdateCommand lastUpdate;

        @Override
        public AdminDocumentPage page(GatewayIdentity identity, AdminDocumentQuery query) {
            invocations.add("page");
            throwIfNeeded();
            return page == null ? new AdminDocumentPage(0, List.of()) : page;
        }

        @Override
        public AdminDocumentDetail detail(GatewayIdentity identity, String docId) {
            invocations.add("detail");
            throwIfNeeded();
            return detail;
        }

        @Override
        public AdminActionResult update(GatewayIdentity identity, String docId,
                                        AdminDocumentUpdateCommand command) {
            invocations.add("update");
            lastUpdate = command;
            throwIfNeeded();
            return result;
        }

        @Override
        public AdminActionResult delete(GatewayIdentity identity, String docId) {
            invocations.add("delete");
            throwIfNeeded();
            return result;
        }

        @Override
        public AdminActionResult restore(GatewayIdentity identity, String docId) {
            invocations.add("restore");
            throwIfNeeded();
            return result;
        }

        @Override
        public AdminActionResult reindex(GatewayIdentity identity, String docId) {
            invocations.add("reindex");
            throwIfNeeded();
            return result;
        }

        private void throwIfNeeded() {
            if (failure != null) {
                throw failure;
            }
        }

        private void failWith(RuntimeException e) {
            this.failure = e;
        }

        private List<String> invocations() {
            return invocations;
        }
    }
}
