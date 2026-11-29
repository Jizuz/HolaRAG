package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.UploadRejectedException;
import com.holarag.web.security.GatewayAuthFilter;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档上传接口。
 *
 * <p><b>上传即返回</b>：接口只做「鉴权 → 校验 → 落权威源 → 投递事务消息」，
 * 解析与切分在消费端异步进行（README §2.5.1，解析不占用请求线程）。
 *
 * <p><b>错误语义可区分</b>：401 身份缺失、403 越权、413 超限、415 类型不支持。
 * 错误响应只含错误码与公开说明，不含堆栈与内部细节。
 */
@RestController
@RequestMapping("/api/v1/documents")
public class DocumentUploadController {

    private static final Logger log = LoggerFactory.getLogger(DocumentUploadController.class);

    private final DocumentUploadOperation uploadOperation;
    private final DocumentStatusReader statusReader;

    public DocumentUploadController(DocumentUploadOperation uploadOperation,
                                    DocumentStatusReader statusReader) {
        this.uploadOperation = uploadOperation;
        this.statusReader = statusReader;
    }

    /**
     * 上传文档。
     *
     * @param identity        网关注入的身份
     * @param file            文件
     * @param bizDomain       目标业务域
     * @param ownerDept       归属部门（可选）
     * @param permissionTags  权限标签（可重复）
     * @param aclGroups       授权组（可重复）
     */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<DocumentUploadResult> upload(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false) GatewayIdentity identity,
            @RequestParam("file") MultipartFile file,
            @RequestParam("bizDomain") String bizDomain,
            @RequestParam(value = "ownerDept", required = false) String ownerDept,
            @RequestParam(value = "permissionTags", required = false) List<String> permissionTags,
            @RequestParam(value = "aclGroups", required = false) List<String> aclGroups) {

        if (identity == null) {
            // 过滤器未生效或身份缺失：按「无身份」处理，绝不降级为匿名可写
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new DocumentUploadResult(null, "UNAUTHORIZED", 0L));
        }
        DocumentUploadCommand command =
                new DocumentUploadCommand(file, bizDomain, ownerDept, permissionTags, aclGroups);
        DocumentUploadResult result = uploadOperation.upload(identity, command);
        return ResponseEntity.accepted().body(result);
    }

    /**
     * 查询文档状态与失败原因。
     *
     * <p>解析失败时返回状态与原因，调用方可据此把用户导入人工队列。
     *
     * @param docId 文档 ID
     */
    @GetMapping("/{docId}")
    public ResponseEntity<DocumentStatus> status(@PathVariable("docId") String docId) {
        Optional<DocumentStatus> status = statusReader.read(docId);
        if (status.isEmpty()) {
            // 不泄露「该标识是否曾存在」
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(new DocumentStatus(docId, "NOT_FOUND", null, 0L));
        }
        return ResponseEntity.ok(status.get());
    }

    /**
     * 越权（业务域不在可见范围等）。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<DocumentUploadResult> onAccessDenied(AccessDeniedException e) {
        log.warn("[UploadApi] 越权访问被拒绝: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new DocumentUploadResult(null, "FORBIDDEN", 0L));
    }

    /**
     * 上传校验不通过：超限与类型不支持给出不同状态码。
     */
    @ExceptionHandler(UploadRejectedException.class)
    public ResponseEntity<DocumentUploadResult> onUploadRejected(UploadRejectedException e) {
        HttpStatus status = e.kind() == UploadRejectedException.Kind.TOO_LARGE
                ? HttpStatus.PAYLOAD_TOO_LARGE
                : HttpStatus.UNSUPPORTED_MEDIA_TYPE;
        log.warn("[UploadApi] 上传被拒绝 kind={} reason={}", e.kind(), e.getMessage());
        return ResponseEntity.status(status)
                .body(new DocumentUploadResult(null, "UPLOAD_REJECTED", 0L));
    }

    /**
     * 租户写入配额超限（429）。
     *
     * <p>与网关的请求次数限流语义一致（都是 429），但错误体是应用自己的契约。
     */
    @ExceptionHandler(QuotaExceededException.class)
    public ResponseEntity<DocumentUploadResult> onQuotaExceeded(QuotaExceededException e) {
        log.warn("[UploadApi] 租户上传配额超限: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new DocumentUploadResult(null, "QUOTA_EXCEEDED", 0L));
    }

    /**
     * 参数非法。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<DocumentUploadResult> onIllegalArgument(IllegalArgumentException e) {
        log.warn("[UploadApi] 参数非法: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new DocumentUploadResult(null, "BAD_REQUEST", 0L));
    }

    /**
     * 兜底：内部错误不外泄细节。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<DocumentUploadResult> onUnexpected(Exception e) {
        log.error("[UploadApi] 上传处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new DocumentUploadResult(null, "INTERNAL_ERROR", 0L));
    }
}
