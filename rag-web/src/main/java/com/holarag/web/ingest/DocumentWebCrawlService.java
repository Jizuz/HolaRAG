package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.parsing.WebCrawler;

import io.github.resilience4j.bulkhead.Bulkhead;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 网页抓取入库：许可 → 抓取 → 落库。
 *
 * <p><b>先判定后抓取</b>：可见范围与配额在抓取<b>之前</b>判定。
 * 否则越权请求就能借网关探测目标地址的可达性——SSRF 防护能拦内网地址，
 * 拦不住「这个外网域名连不连得上」这类探测。
 *
 * <p><b>抓取正文以 Markdown 形态入库</b>：正文提取已在抓取侧完成，
 * 存原始 HTML 会让解析端重复提取一遍，还把脚本与样式带进切分。
 *
 * <p><b>并发有上界</b>：抓取占用请求线程且最长可达超时上限，
 * 舱壁把并发压在配置值以内，洪峰时快速失败而不是打满 Web 容器线程池。
 */
public class DocumentWebCrawlService implements DocumentWebCrawlOperation {

    private static final Logger log = LoggerFactory.getLogger(DocumentWebCrawlService.class);

    /** 抓取正文在对象存储中的扩展名（决定解析端的切分策略）。 */
    private static final String MARKDOWN_EXTENSION = ".md";

    private final DocumentIngestWriter ingestWriter;
    private final WebCrawler crawler;
    private final Bulkhead bulkhead;

    public DocumentWebCrawlService(DocumentIngestWriter ingestWriter,
                                   WebCrawler crawler,
                                   Bulkhead bulkhead) {
        this.ingestWriter = ingestWriter;
        this.crawler = crawler;
        this.bulkhead = bulkhead;
    }

    /**
     * 抓取网页并入库。
     *
     * @param identity 网关注入的身份
     * @param command  抓取指令
     * @return 受理结果
     */
    @Override
    public DocumentUploadResult crawl(GatewayIdentity identity, DocumentCrawlCommand command) {
        if (command.url() == null || command.url().isBlank()) {
            throw new IllegalArgumentException("url 必填");
        }
        // ① 写入许可：可见范围 + 租户配额（**必须在抓取之前**）
        IngestPermit permit = ingestWriter.permit(identity, command.bizDomain(), command.aclGroups());

        // ② 抓取（舱壁限制并发，超限直接拒绝不排队）
        return bulkhead.executeSupplier(() -> fetchAndStore(permit, command));
    }

    private DocumentUploadResult fetchAndStore(IngestPermit permit, DocumentCrawlCommand command) {
        WebCrawler.CrawledPage page = crawler.fetchPage(command.url());

        String title = resolveTitle(command.title(), page.title(), command.url());
        byte[] content = page.content().getBytes(StandardCharsets.UTF_8);

        DocumentUploadResult result = ingestWriter.store(permit,
                new ByteArrayInputStream(content), content.length,
                objectFileName(title), "markdown", title,
                command.ownerDept(), command.permissionTags(), command.aclGroups());
        log.info("[WebCrawlService] 抓取入库已受理 docId={} url={} title={}",
                result.docId(), command.url(), title);
        return result;
    }

    /**
     * 标题取值：请求指定值 > 网页标题 > URL。
     *
     * <p>三段兜底是必要的：网页可能没有 {@code <title>}（SPA、空页面），
     * 而标题是管理列表里唯一的可读标识。
     */
    static String resolveTitle(String requested, String pageTitle, String url) {
        if (requested != null && !requested.isBlank()) {
            return truncate(requested.trim());
        }
        if (pageTitle != null && !pageTitle.isBlank()) {
            return truncate(pageTitle.trim());
        }
        return truncate(url == null ? "" : url.trim());
    }

    /**
     * 对象存储中的文件名：由标题派生，扩展名固定为 {@code .md}。
     */
    private static String objectFileName(String title) {
        String base = title == null || title.isBlank() ? "document" : title.trim();
        // 文件名里的路径分隔符由对象存储实现统一替换，这里只做长度兜底
        String safe = base.length() > 120 ? base.substring(0, 120) : base;
        return safe + MARKDOWN_EXTENSION;
    }

    private static String truncate(String value) {
        return value.length() <= DocumentIngestWriter.MAX_TITLE_LENGTH
                ? value
                : value.substring(0, DocumentIngestWriter.MAX_TITLE_LENGTH);
    }
}
