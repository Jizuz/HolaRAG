package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.ParseException;
import com.holarag.core.parsing.UploadRejectedException;
import com.holarag.web.security.GatewayAuthFilter;

import io.github.resilience4j.bulkhead.BulkheadFullException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 抓取与粘贴入库接口测试（TDD 红阶段，任务 4.1 / 4.3）。
 *
 * <p>错误语义必须精确：抓取失败是<b>上游</b>的问题（502/504），
 * 请求本身不合法才是 400——混用会让调用方分不清「改参数」还是「等对方」。
 */
class DocumentIngestControllerTest {

    private StubCrawlOperation crawlOperation;
    private StubTextOperation textOperation;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        crawlOperation = new StubCrawlOperation();
        textOperation = new StubTextOperation();
        mockMvc = MockMvcBuilders.standaloneSetup(
                new DocumentIngestController(crawlOperation, textOperation)).build();
    }

    @Test
    @DisplayName("抓取缺少身份返回 401 且不进入业务处理")
    void crawlWithoutIdentityRejected() throws Exception {
        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}"))
                .andExpect(status().isUnauthorized());

        assertThat(crawlOperation.invocations).isEmpty();
    }

    @Test
    @DisplayName("粘贴缺少身份返回 401 且不进入业务处理")
    void textWithoutIdentityRejected() throws Exception {
        mockMvc.perform(post("/api/v1/documents/text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"纪要\",\"content\":\"正文\",\"bizDomain\":\"hr\"}"))
                .andExpect(status().isUnauthorized());

        assertThat(textOperation.invocations).isEmpty();
    }

    @Test
    @DisplayName("抓取业务域越权返回 403")
    void crawlAccessDenied() throws Exception {
        crawlOperation.failure = new AccessDeniedException("业务域不在可见范围内");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("抓取参数非法返回 400")
    void crawlBadRequest() throws Exception {
        crawlOperation.failure = new IllegalArgumentException("url 必填");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("抓取被安全策略拒绝返回 400")
    void crawlRejectedByPolicy() throws Exception {
        crawlOperation.failure = new ParseException(ParseException.Reason.REJECTED, "协议不被允许");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"file:///etc/passwd\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("抓取正文为空返回 422")
    void crawlEmptyContent() throws Exception {
        crawlOperation.failure = new ParseException(ParseException.Reason.EMPTY_CONTENT, "网页正文为空");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    @DisplayName("抓取失败返回 502")
    void crawlUpstreamFailure() throws Exception {
        crawlOperation.failure = new ParseException(ParseException.Reason.PARSE_ERROR, "抓取失败");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadGateway());
    }

    @Test
    @DisplayName("抓取超时返回 504")
    void crawlTimeout() throws Exception {
        crawlOperation.failure = new ParseException(ParseException.Reason.TIMEOUT, "抓取超时");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isGatewayTimeout());
    }

    @Test
    @DisplayName("抓取资源超限返回 413")
    void crawlLimitExceeded() throws Exception {
        crawlOperation.failure = new ParseException(ParseException.Reason.LIMIT_EXCEEDED, "响应体超过上限");

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    @DisplayName("抓取并发超限返回 429")
    void crawlBulkheadFull() throws Exception {
        crawlOperation.failure = BulkheadFullException.createBulkheadFullException(
                io.github.resilience4j.bulkhead.Bulkhead.ofDefaults("webCrawl"));

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    @DisplayName("粘贴正文为空返回 400")
    void textBlankContent() throws Exception {
        textOperation.failure = new IllegalArgumentException("正文不能为空");

        mockMvc.perform(post("/api/v1/documents/text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"纪要\",\"content\":\"\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("粘贴正文超限返回 413")
    void textTooLarge() throws Exception {
        textOperation.failure = new UploadRejectedException(
                UploadRejectedException.Kind.TOO_LARGE, "正文大小超过上限");

        mockMvc.perform(post("/api/v1/documents/text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"纪要\",\"content\":\"x\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isPayloadTooLarge());
    }

    @Test
    @DisplayName("抓取成功返回 202 与受理结果")
    void crawlAccepted() throws Exception {
        crawlOperation.result = new DocumentUploadResult("doc-1", "PENDING", 1L);

        mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.docId").value("doc-1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.version").value(1));
    }

    @Test
    @DisplayName("粘贴成功返回 202 与受理结果")
    void textAccepted() throws Exception {
        textOperation.result = new DocumentUploadResult("doc-2", "PENDING", 1L);

        mockMvc.perform(post("/api/v1/documents/text")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"纪要\",\"content\":\"正文\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.docId").value("doc-2"));
    }

    @Test
    @DisplayName("错误响应只含错误码，不泄露内部细节")
    void errorBodyHasNoInternalDetail() throws Exception {
        crawlOperation.failure = new IllegalStateException("jdbc:mysql://user:pwd@host/db 异常");

        String body = mockMvc.perform(post("/api/v1/documents/crawl")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\":\"http://a/b\",\"bizDomain\":\"hr\"}")
                        .requestAttr(GatewayAuthFilter.ATTRIBUTE_IDENTITY, identity()))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.stackTrace").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("jdbc:mysql").doesNotContain("pwd");
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    /** 抓取操作替身。 */
    private static final class StubCrawlOperation implements DocumentWebCrawlOperation {

        private final List<String> invocations = new ArrayList<>();
        private RuntimeException failure;
        private DocumentUploadResult result = new DocumentUploadResult("doc-1", "PENDING", 1L);

        @Override
        public DocumentUploadResult crawl(GatewayIdentity identity, DocumentCrawlCommand command) {
            invocations.add("crawl");
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }

    /** 粘贴操作替身。 */
    private static final class StubTextOperation implements DocumentTextIngestOperation {

        private final List<String> invocations = new ArrayList<>();
        private RuntimeException failure;
        private DocumentUploadResult result = new DocumentUploadResult("doc-2", "PENDING", 1L);

        @Override
        public DocumentUploadResult ingest(GatewayIdentity identity, DocumentTextCommand command) {
            invocations.add("ingest");
            if (failure != null) {
                throw failure;
            }
            return result;
        }
    }
}
