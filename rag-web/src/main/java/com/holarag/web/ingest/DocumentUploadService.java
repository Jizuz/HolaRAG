package com.holarag.web.ingest;

import com.holarag.core.auth.AccessDeniedException;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.Visibility;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.parsing.UploadGuard;
import com.holarag.core.parsing.UploadRejectedException;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.mq.tx.TxMessageProducer;

import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;

/**
 * 上传编排：鉴权后校验 → 落对象存储 → 写权威源 → 投递事务消息。
 *
 * <p><b>顺序不可换</b>：任何一步失败都不得留下「有文档无消息」或「有文件无文档」的
 * 半成品状态——
 * <ol>
 *   <li>可见范围校验（业务域越权 → 拒绝，不落任何数据）；</li>
 *   <li>大小校验（用容器给出的长度，<b>不把超限文件读进内存</b>）；</li>
 *   <li>类型校验（只读文件头，够判魔数即可）；</li>
 *   <li>原始文件落对象存储（消费端要靠它解析）；</li>
 *   <li>{@code doc_info} 与 {@code tx_log} 同事务写入 + 事务消息投递。</li>
 * </ol>
 *
 * <p>第 ④ 步之后若第 ⑤ 步失败，尽力删除已存对象，避免留下无人引用的孤儿文件。
 */
public class DocumentUploadService implements DocumentUploadOperation {

    private static final Logger log = LoggerFactory.getLogger(DocumentUploadService.class);

    /** 类型校验所需的文件头字节数：足够覆盖各格式的魔数。 */
    private static final int HEAD_BYTES = 64 * 1024;

    /** 标题长度上限（与 {@code doc_info.title} 列宽一致）。 */
    private static final int MAX_TITLE_LENGTH = 255;

    private final UploadGuard uploadGuard;
    private final GatewayIdentityResolver identityResolver;
    private final DocumentObjectStore objectStore;
    private final DocumentMetadataRepository metadataRepository;
    private final TxMessageProducer producer;
    private final TenantUploadQuota uploadQuota;

    public DocumentUploadService(UploadGuard uploadGuard,
                                 GatewayIdentityResolver identityResolver,
                                 DocumentObjectStore objectStore,
                                 DocumentMetadataRepository metadataRepository,
                                 TxMessageProducer producer) {
        this(uploadGuard, identityResolver, objectStore, metadataRepository, producer, null);
    }

    public DocumentUploadService(UploadGuard uploadGuard,
                                 GatewayIdentityResolver identityResolver,
                                 DocumentObjectStore objectStore,
                                 DocumentMetadataRepository metadataRepository,
                                 TxMessageProducer producer,
                                 TenantUploadQuota uploadQuota) {
        this.uploadGuard = uploadGuard;
        this.identityResolver = identityResolver;
        this.objectStore = objectStore;
        this.metadataRepository = metadataRepository;
        this.producer = producer;
        this.uploadQuota = uploadQuota;
    }

    @Override
    public DocumentUploadResult upload(GatewayIdentity identity, DocumentUploadCommand command) {
        // ① 可见范围：业务域必须在调用方可见范围内
        Visibility visibility = identityResolver.resolve(identity);
        if (!visibility.bizDomains().contains(command.bizDomain())) {
            throw new AccessDeniedException("业务域不在可见范围内: " + command.bizDomain());
        }
        if (visibility.tenantId() == null || visibility.tenantId().isBlank()) {
            throw new AccessDeniedException("无法确定租户，拒绝写入");
        }

        // 租户写入配额：超限直接拒绝，**不进入存储与解析**——
        // 单租户批量上传会把解析流水线打满，进而拖累共享实例上的检索链路
        if (uploadQuota != null && !uploadQuota.tryAcquire(visibility.tenantId())) {
            throw new QuotaExceededException("租户上传配额已用尽，请稍后重试");
        }

        MultipartFile file = command.file();
        if (file == null || file.isEmpty()) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE, "文件内容为空");
        }

        // ② 大小：先用容器给出的长度判定，避免把超限文件读进内存
        long size = file.getSize();
        if (size > uploadGuard.maxSizeBytes()) {
            throw new UploadRejectedException(UploadRejectedException.Kind.TOO_LARGE,
                    "文件大小超过上限: " + size + " > " + uploadGuard.maxSizeBytes());
        }

        // ③ 类型：只读文件头做魔数判定
        String fileName = file.getOriginalFilename();
        String docType = uploadGuard.check(fileName, readHead(file));

        // ④ 原始文件落对象存储（消费端靠它解析）
        String docId = UUID.randomUUID().toString();
        String objectKey = storeObject(docId, file, size);

        // ⑤ 权威源 + 事务日志 + 事务消息
        long version = 1L;
        try {
            TxMessagePayload payload = new TxMessagePayload(docId, visibility.tenantId(), version, TxMessagePayload.OP_UPSERT);
            producer.sendInTransaction(payload, txId -> {
                metadataRepository.insertPendingDocument(txId, docId, visibility.tenantId(),
                        objectKey, docType, deriveTitle(fileName, docId), command.bizDomain(),
                        command.ownerDept(), command.permissionTags(), command.aclGroups(), version);
                return true;
            });
        } catch (RuntimeException e) {
            // 落库失败 → 已存对象成为孤儿，尽力清理
            objectStore.delete(objectKey);
            throw e;
        }

        log.info("[UploadService] 上传已受理 docId={} tenant={} domain={} type={} size={}",
                docId, visibility.tenantId(), command.bizDomain(), docType, size);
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
    private static String deriveTitle(String fileName, String docId) {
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

    /**
     * 读取文件头用于类型判定。
     */
    private byte[] readHead(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            return input.readNBytes(HEAD_BYTES);
        } catch (IOException e) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE,
                    "文件读取失败: " + e.getMessage());
        }
    }

    /**
     * 存储原始文件。
     */
    private String storeObject(String docId, MultipartFile file, long size) {
        try (InputStream input = file.getInputStream()) {
            return objectStore.put(docId, file.getOriginalFilename(), input, size,
                    file.getContentType());
        } catch (IOException e) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE,
                    "文件读取失败: " + e.getMessage());
        }
    }
}
