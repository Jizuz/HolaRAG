package com.holarag.web.admin;

import com.holarag.core.admin.AdminDocument;
import com.holarag.core.admin.AdminDocumentPage;
import com.holarag.core.admin.AdminDocumentQuery;
import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.IdentityResolutionException;
import com.holarag.core.ingest.DocumentOperationConflictException;
import com.holarag.web.security.GatewayAuthFilter;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 知识库管理接口。
 *
 * <p>基址 {@code /api/v1/admin/documents}，与既有的 {@code /api/v1/documents}
 * （上传 / 状态查询）并存：既有接口的路径与返回结构不变。
 *
 * <p><b>错误语义各归其位</b>，后台要能据此区分不同的问题：
 * <ul>
 *   <li><b>401</b>：缺少最终用户身份——绝不降级为匿名可读；</li>
 *   <li><b>403</b>：可见范围之外 / 缺少业务域写授权；</li>
 *   <li><b>404</b>：文档不存在<b>或对调用方不可见</b>——两者不可区分，
 *       否则 403 等于确认了文档存在；</li>
 *   <li><b>409</b>：状态冲突（对非已删除文档执行恢复、版本被并发改动）；</li>
 *   <li><b>400</b>：参数不合法（含业务域不在可见范围）。</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/admin/documents")
public class DocumentAdminController {

    private static final Logger log = LoggerFactory.getLogger(DocumentAdminController.class);

    /** 默认每页条数。 */
    public static final int DEFAULT_PAGE_SIZE = 20;

    /** 每页条数上限：防止一次拉爆管理后台。 */
    public static final int MAX_PAGE_SIZE = 100;

    private final DocumentAdminOperation operation;

    public DocumentAdminController(DocumentAdminOperation operation) {
        this.operation = operation;
    }

    /**
     * 分页查询文档。
     *
     * @param identity  网关注入的身份
     * @param bizDomain 业务域筛选（可空）
     * @param status    状态筛选（可空；不传时排除已删除文档）
     * @param keyword   标题关键字（可空）
     * @param page      页码（从 1 开始）
     * @param size      每页条数
     * @return 分页结果
     */
    @GetMapping("/page")
    public ResponseEntity<?> page(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @RequestParam(value = "bizDomain", required = false) String bizDomain,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "size", defaultValue = "" + DEFAULT_PAGE_SIZE) int size) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        if (page < 1 || size < 1 || size > MAX_PAGE_SIZE) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new AdminErrorResponse("BAD_REQUEST", "分页参数不合法"));
        }
        int offset = (int) Math.min((long) (page - 1) * size, Integer.MAX_VALUE);
        AdminDocumentPage result = operation.page(identity,
                new AdminDocumentQuery(null, null, bizDomain, status, keyword, offset, size));

        List<DocumentSummary> items = result.items().stream()
                .map(DocumentAdminController::toSummary)
                .toList();
        return ResponseEntity.ok(new DocumentPageResponse(result.total(), page, size, items));
    }

    /**
     * 查询文档详情。
     */
    @GetMapping("/{docId}")
    public ResponseEntity<?> detail(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @PathVariable("docId") String docId) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        AdminDocumentDetail detail = operation.detail(identity, docId);
        AdminDocument document = detail.document();
        return ResponseEntity.ok(new DocumentDetailResponse(
                document.docId(), document.title(), document.docType(), document.bizDomain(),
                document.ownerDept(), document.permissionTags(), document.aclGroups(),
                document.status(), document.statusReason(), document.version(), document.contentHash(),
                detail.chunkCount(), document.createdAt(), document.updatedAt()));
    }

    /**
     * 编辑文档元数据：推进版本并重新入库。
     */
    @PutMapping("/{docId}")
    public ResponseEntity<?> update(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @PathVariable("docId") String docId,
            @RequestBody AdminDocumentUpdateCommand command) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        if (command == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new AdminErrorResponse("BAD_REQUEST", "请求体不能为空"));
        }
        AdminActionResult result = operation.update(identity, docId, command);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new DocumentActionResponse(result.docId(), result.status(), result.version()));
    }

    /**
     * 软删文档：权威源即时失效，索引异步清理。
     */
    @DeleteMapping("/{docId}")
    public ResponseEntity<?> delete(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @PathVariable("docId") String docId) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        AdminActionResult result = operation.delete(identity, docId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new DocumentActionResponse(result.docId(), result.status(), result.version()));
    }

    /**
     * 恢复文档：仅对已删除文档生效。
     */
    @PostMapping("/{docId}/restore")
    public ResponseEntity<?> restore(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @PathVariable("docId") String docId) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        AdminActionResult result = operation.restore(identity, docId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new DocumentActionResponse(result.docId(), result.status(), result.version()));
    }

    /**
     * 重建索引：推进版本并重新入库，重新产出分片与索引项。
     */
    @PostMapping("/{docId}/reindex")
    public ResponseEntity<?> reindex(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @PathVariable("docId") String docId) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        AdminActionResult result = operation.reindex(identity, docId);
        return ResponseEntity.status(HttpStatus.ACCEPTED)
                .body(new DocumentActionResponse(result.docId(), result.status(), result.version()));
    }

    /**
     * 越权：可见范围之外或缺少业务域写授权。
     */
    @ExceptionHandler({AccessDeniedException.class, IdentityResolutionException.class})
    public ResponseEntity<AdminErrorResponse> onAccessDenied(RuntimeException e) {
        log.warn("[AdminApi] 访问被拒绝: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new AdminErrorResponse("FORBIDDEN", "无权访问该范围的知识库"));
    }

    /**
     * 文档不存在或不可见——两者返回同一个结果。
     */
    @ExceptionHandler(AdminDocumentNotFoundException.class)
    public ResponseEntity<AdminErrorResponse> onNotFound(AdminDocumentNotFoundException e) {
        log.info("[AdminApi] 文档不存在或不可见: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new AdminErrorResponse("NOT_FOUND", "文档不存在"));
    }

    /**
     * 状态冲突：恢复非已删除文档、版本被并发改动。
     */
    @ExceptionHandler(DocumentOperationConflictException.class)
    public ResponseEntity<AdminErrorResponse> onConflict(DocumentOperationConflictException e) {
        log.info("[AdminApi] 操作与当前状态冲突: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(new AdminErrorResponse("CONFLICT", "文档状态已变化，操作未执行"));
    }

    /**
     * 参数不合法。
     */
    @ExceptionHandler({AdminBadRequestException.class, IllegalArgumentException.class})
    public ResponseEntity<AdminErrorResponse> onBadRequest(RuntimeException e) {
        log.info("[AdminApi] 参数不合法: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new AdminErrorResponse("BAD_REQUEST", e.getMessage()));
    }

    /**
     * 兜底：内部错误不外泄细节。
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<AdminErrorResponse> onUnexpected(Exception e) {
        log.error("[AdminApi] 管理操作异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new AdminErrorResponse("INTERNAL_ERROR", "服务内部错误"));
    }

    private static DocumentSummary toSummary(AdminDocument document) {
        return new DocumentSummary(document.docId(), document.title(), document.docType(),
                document.bizDomain(), document.ownerDept(), document.permissionTags(),
                document.aclGroups(), document.status(), document.statusReason(), document.version(),
                document.chunkCount(), document.createdAt(), document.updatedAt());
    }
}
