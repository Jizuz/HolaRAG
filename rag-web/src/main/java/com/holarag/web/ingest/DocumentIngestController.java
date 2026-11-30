package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.IdentityResolutionException;
import com.holarag.core.parsing.ParseException;
import com.holarag.core.parsing.UploadRejectedException;
import com.holarag.web.security.GatewayAuthFilter;

import io.github.resilience4j.bulkhead.BulkheadFullException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档写入接口（网页抓取 / 粘贴文本）。
 *
 * <p>与文件上传同属写入通路：<b>授权口径一致</b>（业务域在可见范围内即可，
 * 不额外要求 {@code kb:{业务域}:write}）——那条写授权是给管理面的
 * 「改既有内容」用的，新增一份内容不需要。
 *
 * <p><b>错误语义分清「谁的错」</b>：
 * <ul>
 *   <li><b>400</b>——请求本身不合法（URL 缺失、协议不被允许、标题/正文为空）；</li>
 *   <li><b>413</b>——内容或资源超限（正文大小、响应体大小、重定向次数）；</li>
 *   <li><b>422</b>——请求没问题，但目标内容不可入库（网页正文为空）；</li>
 *   <li><b>502 / 504</b>——<b>上游</b>的问题（抓取失败 / 抓取超时）；</li>
 *   <li><b>429</b>——租户写入配额超限或抓取并发超限。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentIngestController {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestController.class);

    private final DocumentWebCrawlOperation crawlOperation;
    private final DocumentTextIngestOperation textOperation;

    public DocumentIngestController(DocumentWebCrawlOperation crawlOperation,
                                   DocumentTextIngestOperation textOperation) {
        this.crawlOperation = crawlOperation;
        this.textOperation = textOperation;
    }

    /**
     * 网页抓取入库。
     */
    @PostMapping("/crawl")
    public ResponseEntity<?> crawl(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @RequestBody DocumentCrawlCommand command) {

        if (identity == null) {
            return unauthorized();
        }
        if (command == null) {
            return badRequest("请求体不能为空");
        }
        DocumentUploadResult result = crawlOperation.crawl(identity, command);
        return accepted(result);
    }

    /**
     * 粘贴文本入库。
     */
    @PostMapping("/text")
    public ResponseEntity<?> text(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @RequestBody DocumentTextCommand command) {

        if (identity == null) {
            return unauthorized();
        }
        if (command == null) {
            return badRequest("请求体不能为空");
        }
        DocumentUploadResult result = textOperation.ingest(identity, command);
        return accepted(result);
    }

    private static ResponseEntity<?> accepted(DocumentUploadResult result) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(result);
    }

    private static ResponseEntity<?> unauthorized() {
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new DocumentUploadResult(null, "UNAUTHORIZED", 0L));
    }

    private static ResponseEntity<?> badRequest(String message) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new DocumentUploadResult(null, "BAD_REQUEST", 0L));
    }

    /**
     * 越权：业务域不在可见范围 / 租户归属歧义。
     */
    @ExceptionHandler({AccessDeniedException.class, IdentityResolutionException.class})
    public ResponseEntity<DocumentUploadResult> onAccessDenied(RuntimeException e) {
        log.warn("[IngestApi] 越权访问被拒绝: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new DocumentUploadResult(null, "FORBIDDEN", 0L));
    }

    /**
     * 上传校验不通过：超限 413，类型不支持 415。
     */
    @ExceptionHandler(UploadRejectedException.class)
    public ResponseEntity<DocumentUploadResult> onUploadRejected(UploadRejectedException e) {
        HttpStatus status = e.kind() == UploadRejectedException.Kind.TOO_LARGE
                ? HttpStatus.PAYLOAD_TOO_LARGE
                : HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        log.warn("[IngestApi] 内容被拒绝 kind={} reason={}", e.kind(), e.getMessage());
        return ResponseEntity.status(status)
                .body(new DocumentUploadResult(null, "UPLOAD_REJECTED", 0L));
    }

    /**
     * 抓取失败：按失败原因区分「上游失败 / 超时 / 超限 / 被拒 / 正文为空」。
     */
    @ExceptionHandler(ParseException.class)
    public ResponseEntity<DocumentUploadResult> onParseFailure(ParseException e) {
        HttpStatus status = switch (e.reason()) {
            case REJECTED -> HttpStatus.BAD_REQUEST;
            case LIMIT_EXCEEDED -> HttpStatus.PAYLOAD_TOO_LARGE;
            case EMPTY_CONTENT -> HttpStatus.UNPROCESSABLE_ENTITY;
            case TIMEOUT -> HttpStatus.GATEWAY_TIMEOUT;
            case PARSE_ERROR -> HttpStatus.BAD_GATEWAY;
            case UNSUPPORTED_TYPE -> HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        };
        log.warn("[IngestApi] 抓取失败 reason={} status={} detail={}",
                e.reason(), status.value(), e.getMessage());
        return ResponseEntity.status(status)
                .body(new DocumentUploadResult(null, "CRAWL_FAILED", 0L));
    }

    /**
     * 租户写入配额超限 / 抓取并发超限。
     */
    @ExceptionHandler({QuotaExceededException.class, BulkheadFullException.class})
    public ResponseEntity<DocumentUploadResult> onQuotaExceeded(RuntimeException e) {
        log.warn("[IngestApi] 限流: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new DocumentUploadResult(null, "QUOTA_EXCEEDED", 0L));
    }

    /**
     * 参数非法。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<DocumentUploadResult> onIllegalArgument(IllegalArgumentException e) {
        log.warn("[IngestApi] 参数非法: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new DocumentUploadResult(null, "BAD_REQUEST", 0L));
    }

    /**
     * 兜底：内部错误不外泄细节。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<DocumentUploadResult> onUnexpected(Exception e) {
        log.error("[IngestApi] 写入处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new DocumentUploadResult(null, "INTERNAL_ERROR", 0L));
    }
}
