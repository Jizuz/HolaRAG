package com.holarag.web.controller;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.IdentityResolutionException;
import com.holarag.core.auth.Visibility;
import com.holarag.core.retrieval.RetrievalOperation;
import com.holarag.core.retrieval.RetrievalOutcome;
import com.holarag.web.audit.RetrievalAuditService;
import com.holarag.web.config.RetrievalProperties;
import com.holarag.web.security.GatewayAuthFilter;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 检索接口。
 *
 * <p><b>权限过滤由服务端决定</b>：过滤条件来自网关注入身份解析出的可见范围，
 * 接口不接收任何权限标签入参——客户端自称的权限只能收窄、不能扩大。
 *
 * <p><b>返回内容全部经过权威源回表校验</b>：状态非生效、版本落后、权限不满足的分片
 * 一律剔除（README §2.4.1）。
 */
@RestController
@RequestMapping("/api/v1")
public class RetrieveController {

    private static final Logger log = LoggerFactory.getLogger(RetrieveController.class);

    private final RetrievalOperation retrievalOperation;
    private final GatewayIdentityResolver identityResolver;
    private final RetrievalAuditService auditService;
    private final RetrievalProperties properties;

    public RetrieveController(RetrievalOperation retrievalOperation,
                              GatewayIdentityResolver identityResolver,
                              RetrievalAuditService auditService,
                              RetrievalProperties properties) {
        this.retrievalOperation = retrievalOperation;
        this.identityResolver = identityResolver;
        this.auditService = auditService;
        this.properties = properties;
    }

    /**
     * 执行检索。
     *
     * @param identity 网关注入的身份（缺失即拒绝）
     * @param appId    调用方应用 ID（可选，用于审计）
     * @param request  检索参数
     */
    @PostMapping("/retrieve")
    public ResponseEntity<RetrieveResponse> retrieve(
            @RequestAttribute(value = GatewayAuthFilter.ATTRIBUTE_IDENTITY, required = false)
            GatewayIdentity identity,
            @RequestHeader(value = "X-App-Id", required = false) String appId,
            @RequestBody RetrieveRequest request) {

        if (identity == null) {
            // 无身份即拒绝，绝不降级为全库检索
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new RetrieveResponse(java.util.List.of(), "UNAUTHORIZED", true));
        }
        if (request == null || request.query() == null || request.query().isBlank()) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(new RetrieveResponse(java.util.List.of(), "BAD_REQUEST", true));
        }

        int topK = clamp(request.topK());
        Visibility visibility;
        try {
            visibility = identityResolver.resolve(identity);
        } catch (IdentityResolutionException e) {
            log.warn("[RetrieveApi] 身份解析失败: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(new RetrieveResponse(java.util.List.of(), "FORBIDDEN", true));
        }

        // 业务域收窄：与可见域求交集，<b>只能收窄不能扩大</b>。
        // 不在可见范围内时明确报参数非法，而不是静默返回空集——让调用方分得清
        // 「参数不对」与「没查到」。
        String bizDomain = request.bizDomain() == null ? null : request.bizDomain().trim();
        if (bizDomain != null && !bizDomain.isEmpty()) {
            if (!visibility.bizDomains().contains(bizDomain)) {
                log.warn("[RetrieveApi] 业务域不在可见范围内 bizDomain={}", bizDomain);
                return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(new RetrieveResponse(java.util.List.of(), "BAD_REQUEST", true));
            }
            visibility = narrowToDomain(visibility, bizDomain);
        }

        long startNanos = System.nanoTime();
        RetrievalOutcome outcome = retrievalOperation.retrieve(request.query(), topK, visibility);
        long latencyMs = (System.nanoTime() - startNanos) / 1_000_000;

        if (properties.isAuditEnabled()) {
            auditService.record(identity, appId, request.query(), outcome, latencyMs,
                    visibility.tenantId());
        }

        return ResponseEntity.ok(new RetrieveResponse(outcome.chunks(),
                outcome.mode() == null ? "NONE" : outcome.mode().name(), outcome.degraded(),
                outcome.vectorSource()));
    }

    /**
     * 把可见范围收窄到单个业务域。
     *
     * <p>收窄只改业务域，租户与权限标签/授权组保持不变——可见范围本就是服务端算出来的，
     * 这里只是再取一次交集。
     */
    private static Visibility narrowToDomain(Visibility visibility, String bizDomain) {
        return new Visibility(visibility.userId(), visibility.tenantId(),
                java.util.Set.of(bizDomain), visibility.permissionTags(), visibility.aclGroups());
    }

    /**
     * 裁剪 topK：超过上限按上限取值，防止大 topK 拖垮召回。
     */
    private int clamp(Integer topK) {
        int value = topK == null || topK <= 0 ? properties.getDefaultTopK() : topK;
        return Math.min(value, properties.getMaxTopK());
    }
}
