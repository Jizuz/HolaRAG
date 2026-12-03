package com.holarag.web.admin;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.IdentityResolutionException;
import com.holarag.web.security.GatewayAuthFilter;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 管理面可见范围上下文接口。
 *
 * <p>基址 {@code /api/v1/admin/acl-context}：只读，返回调用方自己的可见业务域与授权组。
 *
 * <p>存在的理由：引擎的 {@code biz_domain} 是<b>数据驱动</b>的（授权映射推导），
 * 前端若自带硬编码词表，选出的域可能不在可见范围内（上传被 403），
 * 编辑时甚至会把文档的业务域悄悄改掉。本端点让前端以引擎为准。
 *
 * <p>错误语义与既有管理面一致：401 缺身份、403 租户归属歧义。
 */
@RestController
@RequestMapping("/api/v1/admin/acl-context")
public class AdminAclContextController {

    private static final Logger log = LoggerFactory.getLogger(AdminAclContextController.class);

    private final AdminAclContextOperation operation;

    public AdminAclContextController(AdminAclContextOperation operation) {
        this.operation = operation;
    }

    /**
     * 查询可见范围上下文。
     */
    @GetMapping
    public ResponseEntity<?> context(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity) {

        if (identity == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new AdminErrorResponse("UNAUTHORIZED", "缺少最终用户身份"));
        }
        AdminAclContext context = operation.resolve(identity);
        return ResponseEntity.ok(new AdminAclContextResponse(context.tenantId(),
                context.bizDomains(), context.aclGroups(), context.permissionTags()));
    }

    /**
     * 越权：可见范围无法确定（租户归属歧义等）。
     */
    @ExceptionHandler({AccessDeniedException.class, IdentityResolutionException.class})
    public ResponseEntity<AdminErrorResponse> onAccessDenied(RuntimeException e) {
        log.warn("[AdminAclContext] 访问被拒绝: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new AdminErrorResponse("FORBIDDEN", "无权访问该范围的知识库"));
    }
}
