package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.UploadRejectedException;
import com.holarag.web.security.GatewayAuthFilter;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 文档上传接口测试（TDD 红阶段，任务 2.1）。
 *
 * <p>接口的错误语义必须精确：<b>413 与 415 要能区分</b>（超限 vs 类型不支持），
 * 否则调用方无法分别处置；<b>401/403 必须先于文件处理</b>，
 * 未通过鉴权的请求不应触碰文件、更不应产生任何数据。
 */
class DocumentUploadControllerTest {

    private StubUploadOperation operation;
    private StubStatusReader statusReader;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        operation = new StubUploadOperation();
        statusReader = new StubStatusReader();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DocumentUploadController(operation, statusReader)).build();
    }

    @Test
    @DisplayName("缺少网关身份时拒绝，且不进入业务处理")
    void missingIdentityRejected() throws Exception {
        mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("doc.pdf", "hello".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "hr"))
                .andExpect(status().isUnauthorized());

        assertThat(operation.invocations()).isEmpty();
    }

    @Test
    @DisplayName("业务域超出可见范围时返回 403")
    void forbiddenBizDomainRejected() throws Exception {
        operation.failWith(new AccessDeniedException("业务域不在可见范围内"));

        mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("doc.pdf", "hello".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "secret")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("文件超限返回 413")
    void tooLargeReturnsPayloadTooLarge() throws Exception {
        operation.failWith(new UploadRejectedException(
                UploadRejectedException.Kind.TOO_LARGE, "文件大小超过上限"));

        mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("big.pdf", "x".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "hr")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    @DisplayName("类型不受支持返回 415")
    void unsupportedTypeReturnsUnsupportedMediaType() throws Exception {
        operation.failWith(new UploadRejectedException(
                UploadRejectedException.Kind.UNSUPPORTED_TYPE, "不支持的文件类型"));

        mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("doc.exe", "x".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "hr")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isUnsupportedMediaType());
    }

    @Test
    @DisplayName("上传成功返回 202 与文档标识、状态、版本号")
    void acceptedUploadReturnsAccepted() throws Exception {
        operation.succeedWith(new DocumentUploadResult("doc-1", "PENDING", 1L));

        mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("doc.pdf", "hello".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "hr")
                        .param("permissionTags", "tag-a")
                        .param("aclGroups", "group-a")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.docId").value("doc-1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.version").value(1));

        assertThat(operation.invocations()).hasSize(1);
        DocumentUploadCommand command = operation.invocations().get(0);
        assertThat(command.bizDomain()).isEqualTo("hr");
        assertThat(command.permissionTags()).containsExactly("tag-a");
        assertThat(command.aclGroups()).containsExactly("group-a");
    }

    @Test
    @DisplayName("错误响应不含堆栈与内部细节")
    void errorResponseLeaksNothing() throws Exception {
        operation.failWith(new AccessDeniedException("业务域不在可见范围内"));

        String body = mockMvc.perform(multipart("/api/v1/documents")
                        .file(file("doc.pdf", "hello".getBytes(StandardCharsets.UTF_8)))
                        .param("bizDomain", "hr")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("com.holarag").doesNotContain("Exception");
    }

    @Test
    @DisplayName("查询文档状态返回状态与失败原因")
    void statusReturnsStateAndReason() throws Exception {
        statusReader.result = new DocumentStatus("doc-1", "PARSE_FAILED", "无文本层，待 OCR", 1L);

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/documents/doc-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PARSE_FAILED"))
                .andExpect(jsonPath("$.statusReason").value("无文本层，待 OCR"));
    }

    @Test
    @DisplayName("查询不存在的文档返回 404，且不泄露其是否曾存在")
    void unknownDocumentReturnsNotFound() throws Exception {
        statusReader.result = null;

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/api/v1/documents/missing"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value("NOT_FOUND"));
    }

    @Test
    @DisplayName("租户配额超限返回 429")
    void quotaExceededReturnsTooManyRequests() throws Exception {
        operation.failWith(new QuotaExceededException("租户上传配额已用尽"));

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .multipart("/api/v1/documents")
                        .file(new org.springframework.mock.web.MockMultipartFile(
                                "file", "doc.pdf", "application/pdf", "x".getBytes()))
                        .param("bizDomain", "hr")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY,
                                new GatewayIdentity("user-1", java.util.Set.of("kb:hr:read"))))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.status").value("QUOTA_EXCEEDED"));
    }

    // ---------- 夹具 ----------

    private static GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    private static MockMultipartFile file(String name, byte[] content) {
        return new MockMultipartFile("file", name, MediaType.APPLICATION_OCTET_STREAM_VALUE, content);
    }

    /**
     * 文档状态查询替身。
     */
    static final class StubStatusReader implements DocumentStatusReader {

        private DocumentStatus result;

        @Override
        public Optional<DocumentStatus> read(String docId) {
            return Optional.ofNullable(result);
        }
    }

    /**
     * 记录调用并可指定失败原因的上传操作替身。
     */
    static final class StubUploadOperation implements DocumentUploadOperation {

        private final List<DocumentUploadCommand> invocations = new ArrayList<>();
        private RuntimeException failure;
        private DocumentUploadResult result =
                new DocumentUploadResult("doc-1", "PENDING", 1L);

        void failWith(RuntimeException failure) {
            this.failure = failure;
        }

        void succeedWith(DocumentUploadResult result) {
            this.result = result;
        }

        List<DocumentUploadCommand> invocations() {
            return invocations;
        }

        @Override
        public DocumentUploadResult upload(GatewayIdentity identity, DocumentUploadCommand command) {
            invocations.add(command);
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }
}
