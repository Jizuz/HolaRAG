package com.holarag.web.admin;

import com.holarag.common.DocumentOperation;
import com.holarag.core.admin.AdminDocument;
import com.holarag.core.admin.AdminDocumentPage;
import com.holarag.core.admin.AdminDocumentQuery;
import com.holarag.core.admin.AdminDocumentRepository;
import com.holarag.core.admin.AdminScopeChecker;
import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.Visibility;
import com.holarag.core.ingest.DocumentOperationConflictException;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.audit.AdminAuditEvent;
import com.holarag.web.audit.AdminAuditService;

import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 知识库管理面编排：可见范围收窄 → 授权判定 → 权威源变更 → 事务消息投递。
 *
 * <p><b>写操作全部走「版本递增 + 事务消息」</b>：文档推进到新版本后由消费端
 * 重新执行入库流水线，分片与索引随之重建。这样管理写操作与上传走的是同一条通路，
 * 不会出现两套对「文档当前内容是什么」的理解。
 *
 * <p><b>授权判定的两道闸门不可互换</b>：
 * <ol>
 *   <li><b>可见范围</b>——由授权映射推导，决定「能不能看到」，不可见按不存在处理；</li>
 *   <li><b>写授权</b>——{@code kb:{业务域}:write}，决定「能不能改」。
 *       可见范围是多人共享的，删除类操作不该由可见性隐含授权。</li>
 * </ol>
 *
 * <p>删除语义的落地见 README §2.5.2：文档状态与分片失效在<b>同一事务</b>内完成，
 * 并投递 {@code operation=DELETE} 的事务消息。
 */
public class DocumentAdminService implements DocumentAdminOperation {

    private static final Logger log = LoggerFactory.getLogger(DocumentAdminService.class);

    /** 删除后的状态。 */
    public static final String STATUS_DELETED = "DELETED";

    /** 受理后等待重新入库的状态。 */
    public static final String STATUS_PENDING = "PENDING";

    private final GatewayIdentityResolver identityResolver;
    private final AdminDocumentRepository adminRepository;
    private final DocumentMetadataRepository metadataRepository;
    private final TxMessageProducer producer;
    private final AdminScopeChecker scopeChecker;
    private final AdminAuditService auditService;

    public DocumentAdminService(GatewayIdentityResolver identityResolver,
                                AdminDocumentRepository adminRepository,
                                DocumentMetadataRepository metadataRepository,
                                TxMessageProducer producer,
                                AdminScopeChecker scopeChecker,
                                AdminAuditService auditService) {
        this.identityResolver = identityResolver;
        this.adminRepository = adminRepository;
        this.metadataRepository = metadataRepository;
        this.producer = producer;
        this.scopeChecker = scopeChecker;
        this.auditService = auditService;
    }

    /**
     * 分页查询文档。
     *
     * @param identity 网关注入的身份
     * @param query    查询条件（可见范围由服务端收窄，不采信入参）
     * @return 一页文档
     */
    @Override
    public AdminDocumentPage page(GatewayIdentity identity, AdminDocumentQuery query) {
        Visibility visibility = resolveVisibility(identity);
        String bizDomain = trimToNull(query.bizDomain());
        Set<String> domains = visibility.bizDomains();
        if (bizDomain != null) {
            if (!domains.contains(bizDomain)) {
                // 明确报参数非法，而不是静默返回空集——让调用方分得清「参数不对」与「没查到」
                throw new AdminBadRequestException("业务域不在可见范围内: " + bizDomain);
            }
            domains = Set.of(bizDomain);
        }
        AdminDocumentQuery effective = new AdminDocumentQuery(
                visibility.tenantId(), domains, bizDomain,
                trimToNull(query.status()), trimToNull(query.keyword()),
                Math.max(query.offset(), 0), Math.max(query.limit(), 1));
        return adminRepository.findPage(effective);
    }

    /**
     * 查询文档详情。
     *
     * @param identity 网关注入的身份
     * @param docId    文档 ID
     * @return 详情
     */
    @Override
    public AdminDocumentDetail detail(GatewayIdentity identity, String docId) {
        Visibility visibility = resolveVisibility(identity);
        AdminDocument document = loadVisible(docId, visibility);
        return new AdminDocumentDetail(document, document.chunkCount());
    }

    /**
     * 编辑文档元数据：推进版本并重新入库，使权限字段随分片重新落库。
     *
     * @param identity 网关注入的身份
     * @param docId    文档 ID
     * @param command  编辑指令
     * @return 受理结果
     */
    @Override
    public AdminActionResult update(GatewayIdentity identity,
                                    String docId,
                                    AdminDocumentUpdateCommand command) {
        AuditContext context = new AuditContext();
        return audited(identity, docId, AdminAuditEvent.OP_EDIT, context, () -> {
        Visibility visibility = resolveVisibility(identity);
        context.tenantId = visibility.tenantId();
        AdminDocument document = loadVisible(docId, visibility);
        context.bizDomain = document.bizDomain();
        requireWrite(identity, document.bizDomain());

        String targetDomain = command.bizDomain() == null
                ? document.bizDomain() : command.bizDomain().trim();
        if (!visibility.bizDomains().contains(targetDomain)) {
            throw new AccessDeniedException("目标业务域不在可见范围内: " + targetDomain);
        }
        List<String> aclGroups = command.aclGroups() == null
                ? document.aclGroups() : command.aclGroups();
        if (aclGroups.isEmpty()) {
            // 授权组为空 → 分片无法参与权限过滤 → 文档将永远召不回来
            throw new AdminBadRequestException("授权组不得为空");
        }
        List<String> permissionTags = command.permissionTags() == null
                ? document.permissionTags() : command.permissionTags();
        String title = command.title() == null ? document.title() : command.title().trim();
        String ownerDept = command.ownerDept() == null ? document.ownerDept() : command.ownerDept();

        long expectedVersion = document.version();
        long newVersion = expectedVersion + 1;
        publish(docId, visibility.tenantId(), newVersion, DocumentOperation.UPSERT,
                txId -> metadataRepository.updateDocumentMetadata(txId, docId, visibility.tenantId(),
                        expectedVersion, title, targetDomain, ownerDept, permissionTags, aclGroups));
        log.info("[AdminService] 文档元数据已更新 docId={} version={}", docId, newVersion);
        return new AdminActionResult(docId, STATUS_PENDING, newVersion);
        });
    }

    /**
     * 软删文档：文档与分片同事务失效，并投递删除事件清理索引。
     *
     * @param identity 网关注入的身份
     * @param docId    文档 ID
     * @return 受理结果
     */
    @Override
    public AdminActionResult delete(GatewayIdentity identity, String docId) {
        AuditContext context = new AuditContext();
        return audited(identity, docId, AdminAuditEvent.OP_DELETE, context, () -> {
        Visibility visibility = resolveVisibility(identity);
        context.tenantId = visibility.tenantId();
        AdminDocument document = loadVisible(docId, visibility);
        context.bizDomain = document.bizDomain();
        requireWrite(identity, document.bizDomain());

        long expectedVersion = document.version();
        long newVersion = expectedVersion + 1;
        publish(docId, visibility.tenantId(), newVersion, DocumentOperation.DELETE,
                txId -> metadataRepository.softDeleteDocument(
                        txId, docId, visibility.tenantId(), expectedVersion));
        log.info("[AdminService] 文档已软删 docId={} version={}", docId, newVersion);
        return new AdminActionResult(docId, STATUS_DELETED, newVersion);
        });
    }

    /**
     * 恢复文档：仅对已删除文档生效，恢复后重新入库产出分片与索引。
     *
     * @param identity 网关注入的身份
     * @param docId    文档 ID
     * @return 受理结果
     */
    @Override
    public AdminActionResult restore(GatewayIdentity identity, String docId) {
        AuditContext context = new AuditContext();
        return audited(identity, docId, AdminAuditEvent.OP_RESTORE, context, () -> {
        Visibility visibility = resolveVisibility(identity);
        context.tenantId = visibility.tenantId();
        AdminDocument document = loadVisible(docId, visibility);
        context.bizDomain = document.bizDomain();
        requireWrite(identity, document.bizDomain());

        long expectedVersion = document.version();
        long newVersion = expectedVersion + 1;
        publish(docId, visibility.tenantId(), newVersion, DocumentOperation.UPSERT,
                txId -> metadataRepository.restoreDocument(
                        txId, docId, visibility.tenantId(), expectedVersion));
        log.info("[AdminService] 文档已恢复 docId={} version={}", docId, newVersion);
        return new AdminActionResult(docId, STATUS_PENDING, newVersion);
        });
    }

    /**
     * 重建索引：推进版本并重新入库，重新产出分片与索引项。
     *
     * @param identity 网关注入的身份
     * @param docId    文档 ID
     * @return 受理结果
     */
    @Override
    public AdminActionResult reindex(GatewayIdentity identity, String docId) {
        AuditContext context = new AuditContext();
        return audited(identity, docId, AdminAuditEvent.OP_REINDEX, context, () -> {
        Visibility visibility = resolveVisibility(identity);
        context.tenantId = visibility.tenantId();
        AdminDocument document = loadVisible(docId, visibility);
        context.bizDomain = document.bizDomain();
        requireWrite(identity, document.bizDomain());

        long expectedVersion = document.version();
        long newVersion = expectedVersion + 1;
        publish(docId, visibility.tenantId(), newVersion, DocumentOperation.UPSERT,
                txId -> metadataRepository.reindexDocument(
                        txId, docId, visibility.tenantId(), expectedVersion));
        log.info("[AdminService] 文档重建索引已受理 docId={} version={}", docId, newVersion);
        return new AdminActionResult(docId, STATUS_PENDING, newVersion);
        });
    }

    /**
     * 包一层审计：成功、被拒、内部失败都留痕。
     *
     * <p><b>被拒也要记</b>：只记成功会让人以为「没人尝试越权」；
     * 而越权尝试恰恰是最该被看见的一类记录。
     *
     * <p>审计是旁路：写审计失败只记日志，不影响操作结果（{@code AdminAuditService} 内部兜底）。
     */
    private AdminActionResult audited(GatewayIdentity identity,
                                      String docId,
                                      String operation,
                                      AuditContext context,
                                      java.util.function.Supplier<AdminActionResult> action) {
        try {
            AdminActionResult result = action.get();
            auditService.record(identity, new AdminAuditEvent(
                    context.tenantId, context.bizDomain, docId, operation,
                    AdminAuditEvent.OUTCOME_OK, java.util.Map.of("version", result.version())));
            return result;
        } catch (AccessDeniedException | DocumentOperationConflictException e) {
            auditService.record(identity, new AdminAuditEvent(
                    context.tenantId, context.bizDomain, docId, operation,
                    AdminAuditEvent.OUTCOME_DENIED,
                    java.util.Map.of("reason", String.valueOf(e.getMessage()))));
            throw e;
        } catch (RuntimeException e) {
            auditService.record(identity, new AdminAuditEvent(
                    context.tenantId, context.bizDomain, docId, operation,
                    AdminAuditEvent.OUTCOME_FAILED,
                    java.util.Map.of("reason", String.valueOf(e.getMessage()))));
            throw e;
        }
    }

    /**
     * 审计上下文：操作过程中逐步补齐的租户与业务域。
     *
     * <p>越权发生在解析可见范围之前时，租户可能仍未知——记空串而非丢弃，
     * 因为「有人试图越权」本身就是需要被看见的事实。
     */
    private static final class AuditContext {
        private String tenantId = "";
        private String bizDomain;
    }

    /**
     * 投递事务消息并执行本地事务。
     *
     * <p><b>本地事务在消息的半消息之后执行</b>：顺序反了会出现
     * 「消息已可见但数据还没写」的窗口。
     */
    private void publish(String docId,
                         String tenantId,
                         long version,
                         String operation,
                         Consumer<String> localTransaction) {
        TxMessagePayload payload = new TxMessagePayload(docId, tenantId, version, operation);
        producer.sendInTransaction(payload, txId -> {
            localTransaction.accept(txId);
            return true;
        });
    }

    /**
     * 解析可见范围。
     *
     * <p>身份缺失或租户不可判定时拒绝，绝不降级为「看得见全部」。
     */
    private Visibility resolveVisibility(GatewayIdentity identity) {
        if (identity == null) {
            throw new AccessDeniedException("缺少最终用户身份");
        }
        Visibility visibility = identityResolver.resolve(identity);
        if (visibility.tenantId() == null || visibility.tenantId().isBlank()) {
            throw new AccessDeniedException("无法确定租户，拒绝操作");
        }
        return visibility;
    }

    /**
     * 载入可见文档；不可见与不存在按同一结果处理。
     */
    private AdminDocument loadVisible(String docId, Visibility visibility) {
        return adminRepository.findByDocId(docId, visibility.tenantId(), visibility.bizDomains())
                .orElseThrow(() -> new AdminDocumentNotFoundException("文档不存在: " + docId));
    }

    /**
     * 写授权判定：必须持有目标业务域的 {@code kb:{业务域}:write}。
     */
    private void requireWrite(GatewayIdentity identity, String bizDomain) {
        if (!scopeChecker.canWrite(identity, bizDomain)) {
            log.warn("[AdminService] 缺少业务域写授权 bizDomain={}", bizDomain);
            throw new AccessDeniedException("缺少业务域写授权: " + bizDomain);
        }
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}
