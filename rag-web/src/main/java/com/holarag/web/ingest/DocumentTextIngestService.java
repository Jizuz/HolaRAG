package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.UploadRejectedException;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 粘贴文本入库：许可 → 标题与正文校验 → 落库。
 *
 * <p><b>正文以 Markdown 形态落对象存储</b>，因此走既有解析链路的结构感知切分——
 * 粘贴的会议纪要、公告通常有标题层级，按纯文本切分会丢掉章节结构。
 *
 * <p><b>标题必填</b>：粘贴没有文件名可推导，而标题是管理列表里唯一的可读标识；
 * 让调用方自己起标题，比事后在列表里对着一段正文猜它是什么要省事。
 */
public class DocumentTextIngestService implements DocumentTextIngestOperation {

    private static final Logger log = LoggerFactory.getLogger(DocumentTextIngestService.class);

    /** 落对象存储的扩展名（决定解析端的切分策略）。 */
    private static final String MARKDOWN_EXTENSION = ".md";

    private final DocumentIngestWriter ingestWriter;
    private final long maxTextBytes;

    public DocumentTextIngestService(DocumentIngestWriter ingestWriter, long maxTextBytes) {
        this.ingestWriter = ingestWriter;
        this.maxTextBytes = maxTextBytes;
    }

    /**
     * 粘贴文本入库。
     *
     * @param identity 网关注入的身份
     * @param command  粘贴指令
     * @return 受理结果
     */
    @Override
    public DocumentUploadResult ingest(GatewayIdentity identity, DocumentTextCommand command) {
        // ① 写入许可：可见范围 + 租户配额（**先鉴权，后校验内容**）
        IngestPermit permit = ingestWriter.permit(identity, command.bizDomain(), command.aclGroups());

        String title = command.title() == null ? "" : command.title().trim();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("标题必填");
        }
        String content = command.content() == null ? "" : command.content();
        if (content.isBlank()) {
            throw new IllegalArgumentException("正文不能为空");
        }

        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maxTextBytes) {
            throw new UploadRejectedException(UploadRejectedException.Kind.TOO_LARGE,
                    "正文大小超过上限: " + bytes.length + " > " + maxTextBytes);
        }

        String titleForStore = title.length() <= DocumentIngestWriter.MAX_TITLE_LENGTH
                ? title : title.substring(0, DocumentIngestWriter.MAX_TITLE_LENGTH);

        DocumentUploadResult result = ingestWriter.store(permit,
                new ByteArrayInputStream(bytes), bytes.length,
                titleForStore + MARKDOWN_EXTENSION, "markdown", titleForStore,
                command.ownerDept(), command.permissionTags(), command.aclGroups());
        log.info("[TextIngestService] 粘贴文本已受理 docId={} tenant={} domain={} size={}",
                result.docId(), permit.tenantId(), permit.bizDomain(), bytes.length);
        return result;
    }
}
