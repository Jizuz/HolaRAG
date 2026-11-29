package com.holarag.core.parsing;

import org.apache.tika.sax.BodyContentHandler;

import org.xml.sax.Attributes;
import org.xml.sax.SAXException;

/**
 * 带上限的正文处理器。
 *
 * <p>大文档必须被硬边界拦住，而不是把堆内存吃光：
 * <ul>
 *   <li><b>页数上限</b>——PDF 逐页解析，每页一个 {@code <div class="page">}；</li>
 *   <li><b>单元格上限</b>——Excel/Word 表格单元格各是一个 {@code <td>}；</li>
 *   <li><b>正文字节上限</b>——按 UTF-8 字节累计，中文文档不会被「字符数看着不大」骗过。</li>
 * </ul>
 *
 * <p>超限以 {@link ParseException.Reason#LIMIT_EXCEEDED} 抛出，
 * 由上层置 {@code PARSE_FAILED} 并记录原因——超限是<b>失败</b>，不是「截断后继续」。
 */
public class LimitingContentHandler extends BodyContentHandler {

    private final int maxPages;
    private final int maxCells;
    private final long maxContentBytes;

    private int pages;
    private int cells;
    private long contentBytes;
    /** 上限命中标记——解析器可能把 SAX 异常包装成自己的异常，异常链会断，标志位才靠得住。 */
    private ParseException limitFailure;

    public LimitingContentHandler(ParseContext context) {
        // -1 表示不限——上限由本类自己判定，才能给出「超的是页数/单元格/字节数」这种可运营的原因
        super(-1);
        this.maxPages = context == null ? 0 : context.maxPages();
        this.maxCells = context == null ? 0 : context.maxCells();
        this.maxContentBytes = context == null ? 0 : context.maxContentBytes();
    }

    @Override
    public void startElement(String uri, String localName, String qName, Attributes attributes)
            throws SAXException {
        if ("div".equals(localName) && isPageElement(attributes)) {
            pages++;
            if (maxPages > 0 && pages > maxPages) {
                throw limit("页数超过上限: " + maxPages);
            }
        } else if ("td".equals(localName) || "th".equals(localName)) {
            cells++;
            if (maxCells > 0 && cells > maxCells) {
                throw limit("单元格数超过上限: " + maxCells);
            }
        }
        super.startElement(uri, localName, qName, attributes);
    }

    @Override
    public void characters(char[] ch, int start, int length) throws SAXException {
        contentBytes += utf8Length(ch, start, length);
        if (maxContentBytes > 0 && contentBytes > maxContentBytes) {
            throw limit("正文大小超过上限: " + maxContentBytes + " 字节");
        }
        super.characters(ch, start, length);
    }

    /**
     * 已解析的页数。
     */
    public int pages() {
        return pages;
    }

    /**
     * 已解析的单元格数。
     */
    public int cells() {
        return cells;
    }

    /**
     * 已解析的正文 UTF-8 字节数。
     */
    public long contentBytes() {
        return contentBytes;
    }

    /**
     * 是否是 PDF 的页容器（Tika 的 PDF 解析器为每页输出一个 {@code <div class="page">}）。
     */
    private static boolean isPageElement(Attributes attributes) {
        String cssClass = attributes.getValue("class");
        return cssClass != null && cssClass.contains("page");
    }

    private SAXException limit(String message) {
        limitFailure = new ParseException(ParseException.Reason.LIMIT_EXCEEDED, message);
        return new SAXException(limitFailure);
    }

    /**
     * 是否命中过上限。
     */
    public boolean limitExceeded() {
        return limitFailure != null;
    }

    /**
     * 上限失败的原始原因（未命中时为 null）。
     */
    public ParseException limitFailure() {
        return limitFailure;
    }

    /**
     * 计算一段字符的 UTF-8 字节数。
     *
     * <p>按码位精确计算：ASCII 1 字节、Latin/Greek 等 2 字节、CJK 3 字节、
     * 代理对（增补平面）4 字节。
     */
    static long utf8Length(char[] ch, int start, int length) {
        long bytes = 0;
        int end = start + length;
        for (int i = start; i < end; i++) {
            char c = ch[i];
            if (c < 0x80) {
                bytes += 1;
            } else if (c < 0x800) {
                bytes += 2;
            } else if (Character.isHighSurrogate(c)
                    && i + 1 < end && Character.isLowSurrogate(ch[i + 1])) {
                bytes += 4;
                i++;
            } else {
                bytes += 3;
            }
        }
        return bytes;
    }
}
