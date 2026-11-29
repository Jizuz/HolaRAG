package com.holarag.core.parsing;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 正文清洗器。
 *
 * <p>README §2.1 的三项清洗要求：空白字符标准化、去除页眉页脚、过滤非法字符。
 * 清洗 SHALL 保留正文的段落边界与顺序。
 */
public class ContentCleaner {

    /** 连续 3 个及以上换行压缩为 2 个。 */
    private static final Pattern EXCESS_BLANK_LINES = Pattern.compile("\n{3,}");

    /** 连续换行压缩为 1 个：归一 Markdown 段落分隔与纯文本单换行。 */
    private static final Pattern CONSECUTIVE_NEWLINES = Pattern.compile("\n{2,}");

    /** 不可见控制字符（保留换行与制表符）。 */
    private static final Pattern CONTROL_CHARS = Pattern.compile("[\\p{Cc}&&[^\\n\\t]]");

    /** 行尾空白。 */
    private static final Pattern TRAILING_SPACE = Pattern.compile("[ \\t]+$", Pattern.MULTILINE);

    /** 页面装饰（页眉页脚）行长度上限：超过此长度视为正文，不参与判定。 */
    private static final int MAX_PAGE_FURNITURE_LENGTH = 50;

    /**
     * 清洗正文（文档级）。
     *
     * @param raw 原始正文
     * @return 清洗后的正文
     */
    public String clean(String raw) {
        String text = normalize(raw);
        if (text.isEmpty()) {
            return text;
        }
        text = removeRepeatedHeaderFooter(text);
        return text.trim();
    }

    /**
     * 空白与控制字符标准化（不做页眉页脚剔除）。
     *
     * <p>连续换行统一压缩为一个换行：Markdown 的段落分隔（空行）与纯文本的单换行
     * 在此归一，使**同一内容的不同格式形态得到相同指纹**（README §2.1）。
     *
     * @param raw 原始文本
     * @return 标准化后的文本
     */
    public String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = CONTROL_CHARS.matcher(raw).replaceAll("");
        text = TRAILING_SPACE.matcher(text).replaceAll("");
        text = text.replace("\r\n", "\n").replace('\r', '\n');
        text = EXCESS_BLANK_LINES.matcher(text).replaceAll("\n\n");
        text = CONSECUTIVE_NEWLINES.matcher(text).replaceAll("\n");
        return text.trim();
    }

    /**
     * 去掉首尾空行，但保留正文内部段落边界。
     */
    private String stripLeadingAndTrailingBlankLines(String text) {
        int start = 0;
        int end = text.length();
        while (start < end && isBlankLine(text, start)) {
            start = nextLineStart(text, start);
        }
        while (end > start && isBlankLineBefore(text, end)) {
            end = previousLineEnd(text, end);
        }
        return text.substring(start, end);
    }

    /**
     * 去除页眉页脚。
     *
     * <p><b>判定方式</b>：页眉页脚是「每页都出现的同一行」，因此在抽取出的正文中
     * <b>重复出现</b>。据此把「出现两次及以上、且行长较短」的判定为页面装饰并剔除。
     *
     * <p>「行长较短」是必要的保护：否则正文中本就重复的短行（如项目符号、表格表头）
     * 会被误删。长正文行不参与判定。
     */
    private String removeRepeatedHeaderFooter(String text) {
        String[] lines = text.split("\n", -1);
        if (lines.length < 3) {
            return text;
        }

        Map<String, Integer> occurrences = new LinkedHashMap<>();
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.length() > MAX_PAGE_FURNITURE_LENGTH) {
                continue;
            }
            occurrences.merge(trimmed, 1, Integer::sum);
        }

        // 首尾对称的短行（页眉页脚同文）同样判为页面装饰
        Set<String> furniture = new LinkedHashSet<>();
        occurrences.forEach((line, count) -> {
            if (count >= 2) {
                furniture.add(line);
            }
        });
        String first = lines[0].trim();
        String last = lines[lines.length - 1].trim();
        if (!first.isEmpty() && first.equals(last) && first.length() <= MAX_PAGE_FURNITURE_LENGTH) {
            furniture.add(first);
        }
        if (furniture.isEmpty()) {
            return text;
        }

        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (furniture.contains(line.trim())) {
                continue;
            }
            sb.append(line).append('\n');
        }
        return sb.toString().trim();
    }

    private boolean isBlankLine(String text, int index) {
        int lineEnd = text.indexOf('\n', index);
        if (lineEnd < 0) {
            lineEnd = text.length();
        }
        return text.substring(index, lineEnd).isBlank();
    }

    private boolean isBlankLineBefore(String text, int end) {
        int lineStart = text.lastIndexOf('\n', end - 1);
        if (lineStart < 0) {
            lineStart = 0;
        } else {
            lineStart++;
        }
        return text.substring(lineStart, end).isBlank();
    }

    private int nextLineStart(String text, int index) {
        int idx = text.indexOf('\n', index);
        return idx < 0 ? text.length() : idx + 1;
    }

    private int previousLineEnd(String text, int end) {
        int idx = text.lastIndexOf('\n', end - 1);
        return idx < 0 ? 0 : idx;
    }
}
