package com.holarag.core.parsing;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;

import java.util.List;

/**
 * 网页正文提取：HTML → Markdown 形态正文。
 *
 * <p>职责边界：<b>只做提取与降噪，不发起网络请求</b>。抓取的安全校验
 * （协议白名单、SSRF 防护、资源上限）在 {@code WebCrawler} 与 SSRF 防护组件中完成——
 * 这样提取逻辑可脱离网络独立测试。
 */
public class WebContentExtractor {

    /** 页面装饰元素选择器：导航栏、广告、页脚、侧栏等非正文内容。 */
    private static final List<String> NOISE_SELECTORS = List.of(
            "nav", "header", "footer", "aside",
            "script", "style", "noscript", "iframe",
            ".nav", ".navbar", ".navigation", ".menu", ".sidebar",
            ".advertisement", ".advert", ".ads", ".ad", ".banner",
            ".footer", ".header", ".comment", ".comments",
            "[role=navigation]", "[role=banner]", "[role=contentinfo]");

    /** 正文容器选择器：优先在这些容器内取正文。 */
    private static final List<String> CONTENT_SELECTORS = List.of(
            "article", "main", "[role=main]", "#content", ".content", ".article", ".post");

    /**
     * 提取网页标题（{@code <title>}).
     *
     * <p>标题是管理面列表里唯一的可读标识——没有它，列表只能显示一串 URL。
     *
     * @param html 原始 HTML
     * @return 页面标题；无标题时返回空串
     */
    public String extractTitle(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document document = Jsoup.parse(html);
        String title = document.title();
        return title == null ? "" : title.trim();
    }

    /**
     * 提取网页正文。
     *
     * @param html 原始 HTML
     * @return Markdown 形态正文；无正文时返回空串
     */
    public String extract(String html) {
        if (html == null || html.isBlank()) {
            return "";
        }
        Document doc = Jsoup.parse(html);
        doc.select("script, style, noscript, iframe").remove();

        Element root = selectContentRoot(doc);
        if (root == null) {
            return "";
        }
        for (String selector : NOISE_SELECTORS) {
            root.select(selector).remove();
        }
        return toMarkdown(root);
    }

    /**
     * 选取正文容器：优先语义化容器，否则退回 body。
     */
    private Element selectContentRoot(Document doc) {
        for (String selector : CONTENT_SELECTORS) {
            Element found = doc.selectFirst(selector);
            if (found != null && !found.text().isBlank()) {
                return found;
            }
        }
        return doc.body();
    }

    /**
     * 将元素转为 Markdown 形态文本。
     *
     * <p>标题按层级加 {@code #} 前缀，段落以空行分隔，列表项保留标记。
     */
    private String toMarkdown(Element root) {
        StringBuilder sb = new StringBuilder();
        for (Element element : root.children()) {
            appendElement(sb, element);
        }
        if (sb.length() == 0) {
            // 容器无子元素时退回自身文本
            return root.text().trim();
        }
        return sb.toString().trim();
    }

    private void appendElement(StringBuilder sb, Element element) {
        String tag = element.tagName();
        switch (tag) {
            case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                int level = Integer.parseInt(tag.substring(1));
                sb.append("#".repeat(level)).append(' ')
                        .append(element.text().trim()).append("\n\n");
            }
            case "p" -> {
                String text = element.text().trim();
                if (!text.isEmpty()) {
                    sb.append(text).append("\n\n");
                }
            }
            case "ul", "ol" -> {
                Elements items = element.select("li");
                for (Element item : items) {
                    sb.append("- ").append(item.text().trim()).append('\n');
                }
                sb.append('\n');
            }
            case "br" -> sb.append('\n');
            case "table" -> {
                sb.append(element.text().trim()).append("\n\n");
            }
            default -> {
                if (element.children().isEmpty()) {
                    String text = element.text().trim();
                    if (!text.isEmpty()) {
                        sb.append(text).append("\n\n");
                    }
                } else {
                    for (Element child : element.children()) {
                        appendElement(sb, child);
                    }
                }
            }
        }
    }
}
