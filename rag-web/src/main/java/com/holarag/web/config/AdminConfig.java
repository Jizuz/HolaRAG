package com.holarag.web.config;

import com.holarag.core.admin.AdminDocumentRepository;
import com.holarag.core.admin.AdminScopeChecker;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.admin.AdminAclContextController;
import com.holarag.web.admin.AdminAclContextOperation;
import com.holarag.web.admin.AdminAclContextService;
import com.holarag.web.admin.DocumentAdminController;
import com.holarag.web.admin.DocumentAdminOperation;
import com.holarag.web.admin.DocumentAdminService;
import com.holarag.web.audit.AdminAuditRepository;
import com.holarag.web.audit.AdminAuditService;
import com.holarag.web.audit.JdbcAdminAuditRepository;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 知识库管理面 Bean 装配。
 *
 * <p>管理面复用既有链路的三样东西，<b>不另起炉灶</b>：
 * <ul>
 *   <li>{@code GatewayIdentityResolver}——可见范围的唯一来源；</li>
 *   <li>{@code DocumentMetadataRepository}——文档主记录与事务日志的同事务写入；</li>
 *   <li>{@code TxMessageProducer}——事务消息投递与 Broker 回查。</li>
 * </ul>
 */
@Configuration
public class AdminConfig {

    /**
     * 管理面读取仓储。
     */
    @Bean
    public AdminDocumentRepository adminDocumentRepository(JdbcTemplate jdbcTemplate) {
        return new AdminDocumentRepository(jdbcTemplate);
    }

    /**
     * 管理面写授权判定。
     */
    @Bean
    public AdminScopeChecker adminScopeChecker() {
        return new AdminScopeChecker();
    }

    /**
     * 管理操作审计写入（谁 / 何时 / 对哪个文档 / 做了什么 / 结果如何）。
     */
    @Bean
    public AdminAuditRepository adminAuditRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcAdminAuditRepository(jdbcTemplate);
    }

    /**
     * 管理操作审计服务（旁路：写失败不影响管理操作本身）。
     */
    @Bean
    public AdminAuditService adminAuditService(AdminAuditRepository repository) {
        return new AdminAuditService(repository);
    }

    /**
     * 管理面可见范围上下文（业务域 / 授权组 / 租户 / 权限标签）。
     */
    @Bean
    public AdminAclContextOperation adminAclContextOperation(GatewayIdentityResolver identityResolver) {
        return new AdminAclContextService(identityResolver);
    }

    /**
     * 管理面编排。
     */
    @Bean
    public DocumentAdminOperation documentAdminOperation(GatewayIdentityResolver identityResolver,
                                                         AdminDocumentRepository adminRepository,
                                                         DocumentMetadataRepository metadataRepository,
                                                         TxMessageProducer producer,
                                                         AdminScopeChecker scopeChecker,
                                                         AdminAuditService auditService) {
        return new DocumentAdminService(identityResolver, adminRepository, metadataRepository,
                producer, scopeChecker, auditService);
    }

    /**
     * 管理接口。
     */
    @Bean
    public DocumentAdminController documentAdminController(DocumentAdminOperation operation) {
        return new DocumentAdminController(operation);
    }

    /**
     * 管理面可见范围上下文接口。
     */
    @Bean
    public AdminAclContextController adminAclContextController(AdminAclContextOperation operation) {
        return new AdminAclContextController(operation);
    }
}
