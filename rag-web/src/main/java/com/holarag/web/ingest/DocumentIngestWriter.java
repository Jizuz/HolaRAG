package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.Visibility;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.mq.tx.TxMessageProducer;

import java.io.InputStream;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 共享写入闸门：所有写入口（文件上传 / 网页抓取 / 粘贴文本）共用的唯一入口。
 *
 * <p><b>闸门分两段</b>：
 * <ol>
 *   <li>{@link #permit}——可见范围判定 + 租户写入配额（配额在此消耗，每请求恰好一次）；</li>
 *   <li>{@link #store}——落对象存储 + {@code doc_info} 与 {@code tx_log} 同事务 + 事务消息投递。</li>
 * </ol>
 *
 * <p>分成两段的原因：抓取入口需要在<b>许可之后</b>才发起网络访问——
 * 否则越权请求就能借网关探测目标地址的可达性（SSRF 防护能拦内网，
 * 拦不住「这个外网域名连不连得上」这类探测）。而抓取又是重操作，
 * 配额检查若放在抓取之后，洪峰会先打满抓取资源再被拦下。
 *
 * <p><b>三条入口共用一道闸门</b>：鉴权口径、配额口径与事务语义不分叉。
 */
public class DocumentIngestWriter {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestWriter.class);

    /** 标题长度上限（与 {@code doc_info.title} 列宽一致）。 */
    public static final int MAX_TITLE_LENGTH = 255;

    private final GatewayIdentityResolver identityResolver;
    private final AclRepository aclRepository;
    private final DocumentObjectStore objectStore;
    private final DocumentMetadataRepository metadataRepository;
    private final TxMessageProducer producer;
    private final TenantUploadQuota uploadQuota;

    public DocumentIngestWriter(GatewayIdentityResolver identityResolver,
                                AclRepository aclRepository,
                                DocumentObjectStore objectStore,
                                DocumentMetadataRepository metadataRepository,
                                TxMessageProducer producer,
                                TenantUploadQuota uploadQuota) {
        this.identityResolver = identityResolver;
        this.aclRepository = aclRepository;
        this.objectStore = objectStore;
        this.metadataRepository = metadataRepository;
        this.producer = producer;
        this.uploadQuota = uploadQuota;
    }

    /**
     * 写入闸门的前半段：可见范围判定与租户配额。
     *
     * @param identity  网关注入的身份
     * @param bizDomain 目标业务域
     * @return 写入许可
     * @throws AccessDeniedException     身份缺失、业务域越权或租户不可判定
     * @throws QuotaExceededException   租户写入配额超限
     */
    public IngestPermit permit(GatewayIdentity identity, String bizDomain, List<String> aclGroups) {
        if (identity == null) {
            throw new AccessDeniedException("缺少最终用户身份");
        }
        Visibility visibility = identityResolver.resolve(identity);
        if (visibility.tenantId() == null || visibility.tenantId().isBlank()) {
            throw new AccessDeniedException("无法确定租户，拒绝写入");
        }
        if (bizDomain == null || bizDomain.isBlank()
                || !visibility.bizDomains().contains(bizDomain.trim())) {
            throw new AccessDeniedException("业务域不在可见范围内: " + bizDomain);
        }
        // 授权组归属：闸门此前只校验业务域，等于任何调用方都能把内容
        // 「发布」到别人的授权组——组是可见范围的强约束维度，不能由调用方随意指定
        Set<String> visibleGroups = visibility.aclGroups();
        for (String group : aclGroups == null ? List.<String>of() : aclGroups) {
            if (group == null || group.isBlank()) {
                continue;
            }
            if (!visibleGroups.contains(group.trim())) {
                throw new AccessDeniedException("授权组不在可见范围内: " + group);
            }
        }
        // 配额：超限直接拒绝，不进入存储与解析——单租户批量写入会把解析流水线打满
        if (uploadQuota != null && !uploadQuota.tryAcquire(visibility.tenantId())) {
            throw new QuotaExceededException("租户上传配额已用尽，请稍后重试");
        }
        return new IngestPermit(identity.userId(), visibility.tenantId(), bizDomain.trim(),
                visibleGroups, List.copyOf(visibility.permissionTags()));
    }

    /**
     * 权限标签兜底：调用方未指定时按「指定授权组的标签 → 调用方可见标签」推导。
     *
     * <p><b>为什么必须有兜底</b>：{@code permission_tag} 是「任一命中即可见」的 OR 维度，
     * 空标签集与任何可见标签集都无交集——分片会<b>对所有人不可见</b>，
     * 表现为「上传成功、索引里有分片、检索一条都召不回来」。
     * 授权组是强约束载体（组内 AND），标签跟随组最贴合语义。
     *
     * @param permit      写入许可（携带可见授权组与可见标签）
     * @param aclGroups   文档所属授权组
     * @param requested   调用方指定的权限标签（可空）
     * @return 落库用的权限标签
     */
    public List<String> resolvePermissionTags(IngestPermit permit,
                                               List<String> aclGroups,
                                               List<String> requested) {
        if (requested != null && !requested.isEmpty()) {
            return List.copyOf(requested);
        }
        Set<String> groups = new LinkedHashSet<>();
        if (aclGroups != null) {
            for (String group : aclGroups) {
                if (group != null && !group.isBlank()) {
                    groups.add(group.trim());
                }
            }
        }
        if (!groups.isEmpty()) {
            Collection<String> groupTags = aclRepository.findGroupPermissionTags(groups);
            if (groupTags != null && !groupTags.isEmpty()) {
                return List.copyOf(groupTags);
            }
        }
        if (permit != null && permit.visiblePermissionTags() != null
                && !permit.visiblePermissionTags().isEmpty()) {
            return List.copyOf(permit.visiblePermissionTags());
        }
        // 仍为空：无标签约束的分片对「有标签的读者」不可见（过滤侧语义缺口，见 README 已知限制）
        log.warn("[IngestWriter] 未能推导权限标签：授权组 {} 无标签且调用方无可见标签", groups);
        return List.of();
    }

    /**
     * 写入闸门的后半段：落对象存储 + 权威源与事务日志同事务 + 事务消息投递。
     *
     * @param permit         写入许可（业务域取自许可）
     * @param content        内容流（<b>由本方法关闭</b>）
     * @param size           内容字节数
     * @param fileName       文件名（对象存储用）
     * @param docType        文档类型（决定解析与切分策略）
     * @param title          标题（为空时按文件名推导）
     * @param ownerDept      归属部门
     * @param permissionTags 权限标签
     * @param aclGroups      授权组
     * @return 受理结果
     */
    public DocumentUploadResult store(IngestPermit permit,
                                      InputStream content,
                                      long size,
                                      String fileName,
                                      String docType,
                                      String title,
                                      String ownerDept,
                                      List<String> permissionTags,
                                      List<String> aclGroups) {
        String docId = UUID.randomUUID().toString();
        String objectKey = objectStore.put(docId, fileName, content, size, null);
        long version = 1L;
        try {
            TxMessagePayload payload =
                    new TxMessagePayload(docId, permit.tenantId(), version, TxMessagePayload.OP_UPSERT);
            producer.sendInTransaction(payload, txId -> {
                metadataRepository.insertPendingDocument(txId, docId, permit.tenantId(),
                        objectKey, docType, title == null ? deriveTitle(fileName, docId) : title,
                        permit.bizDomain(), ownerDept,
                        resolvePermissionTags(permit, aclGroups, permissionTags), aclGroups, version);
                return true;
            });
        } catch (RuntimeException e) {
            // 落库失败 → 已存对象成为孤儿，尽力清理
            objectStore.delete(objectKey);
            throw e;
        }
        log.info("[IngestWriter] 写入已受理 docId={} tenant={} domain={} type={} size={}",
                docId, permit.tenantId(), permit.bizDomain(), docType, size);
        return new DocumentUploadResult(docId, "PENDING", version);
    }

    /**
     * 由原始文件名推导文档标题（去扩展名）。
     *
     * <p><b>管理面靠标题区分文档</b>：{@code doc_info} 原本只有 object key，
     * 列表页无法回答「这是什么文档」。
     *
     * @param fileName 原始文件名
     * @param docId    文档 ID（文件名缺失时的兜底）
     * @return 标题（长度不超过列宽）
     */
    public static String deriveTitle(String fileName, String docId) {
        if (fileName == null || fileName.isBlank()) {
            return docId;
        }
        String name = fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            name = name.substring(0, dot);
        }
        name = name.trim();
        if (name.isEmpty()) {
            return docId;
        }
        return name.length() <= MAX_TITLE_LENGTH ? name : name.substring(0, MAX_TITLE_LENGTH);
    }
}
