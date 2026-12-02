package com.holarag.web.audit;

import com.holarag.core.auth.GatewayIdentity;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 管理操作审计写入。
 *
 * <p><b>审计失败不影响管理操作</b>：与检索审计同一约定——写审计是旁路行为，
 * 让它成为管理面的可用性单点得不偿失。
 *
 * <p><b>被拒绝的尝试同样留痕</b>：只记成功会让人以为「没人尝试越权」；
 * 而越权尝试恰恰是最该被看见的一类记录。
 *
 * <p><b>不落凭证明文</b>：只记录操作本身，不记录任何令牌或请求头原文。
 */
public class AdminAuditService {

    private static final Logger log = LoggerFactory.getLogger(AdminAuditService.class);

    private final AdminAuditRepository repository;

    public AdminAuditService(AdminAuditRepository repository) {
        this.repository = repository;
    }

    /**
     * 记录一次管理操作。
     *
     * @param identity 操作者身份（缺失则不记——没有操作者的审计没有意义）
     * @param event    事件
     */
    public void record(GatewayIdentity identity, AdminAuditEvent event) {
        if (identity == null || identity.userId() == null || identity.userId().isBlank()) {
            log.warn("[AdminAudit] 缺少操作者身份，跳过审计 operation={}", event.operation());
            return;
        }
        try {
            repository.save(new AdminAuditRecord(
                    UUID.randomUUID().toString(),
                    identity.userId(),
                    event.tenantId(),
                    event.bizDomain(),
                    event.docId(),
                    event.operation(),
                    event.outcome(),
                    event.detail()));
        } catch (RuntimeException e) {
            // 审计是旁路：失败只记日志，不影响管理操作结果
            log.warn("[AdminAudit] 管理操作审计写入失败，不影响操作结果: {}", e.getMessage());
        }
    }
}
