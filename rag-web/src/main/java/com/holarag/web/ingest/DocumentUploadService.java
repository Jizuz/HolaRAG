package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.UploadGuard;
import com.holarag.core.parsing.UploadRejectedException;

import java.io.IOException;
import java.io.InputStream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;

/**
 * 上传编排：写入许可 → 大小与类型校验 → 落库。
 *
 * <p><b>顺序不可换</b>：任何一步失败都不得留下「有文档无消息」或「有文件无文档」的
 * 半成品状态——
 * <ol>
 *   <li>可见范围校验 + 租户写入配额（共享写入闸门的第一段，业务域越权 → 拒绝，不落任何数据）；</li>
 *   <li>大小校验（用容器给出的长度，<b>不把超限文件读进内存</b>）；</li>
 *   <li>类型校验（只读文件头，够判魔数即可）；</li>
 *   <li>落对象存储 + {@code doc_info} 与 {@code tx_log} 同事务写入 + 事务消息投递（共享写入闸门的第二段）。</li>
 * </ol>
 *
 * <p>落库失败时闸门会尽力删除已存对象，避免留下无人引用的孤儿文件。
 */
public class DocumentUploadService implements DocumentUploadOperation {

    private static final Logger log = LoggerFactory.getLogger(DocumentUploadService.class);

    /** 类型校验所需的文件头字节数：足够覆盖各格式的魔数。 */
    private static final int HEAD_BYTES = 64 * 1024;

    private final UploadGuard uploadGuard;
    private final DocumentIngestWriter ingestWriter;

    public DocumentUploadService(UploadGuard uploadGuard,
                                 DocumentIngestWriter ingestWriter) {
        this.uploadGuard = uploadGuard;
        this.ingestWriter = ingestWriter;
    }

    @Override
    public DocumentUploadResult upload(GatewayIdentity identity, DocumentUploadCommand command) {
        // ① 可见范围 + 租户写入配额（共享写入闸门的第一段）
        IngestPermit permit = ingestWriter.permit(identity, command.bizDomain(), command.aclGroups());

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

        // ④⑤ 落对象存储 + 权威源 + 事务日志 + 事务消息（共享写入闸门的第二段）
        try (InputStream content = file.getInputStream()) {
            DocumentUploadResult result = ingestWriter.store(permit, content, size, fileName, docType,
                    null, command.ownerDept(), command.permissionTags(), command.aclGroups());
            log.info("[UploadService] 上传已受理 docId={} tenant={} domain={} type={} size={}",
                    result.docId(), permit.tenantId(), permit.bizDomain(), docType, size);
            return result;
        } catch (IOException e) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE,
                    "文件读取失败: " + e.getMessage());
        }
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

}
