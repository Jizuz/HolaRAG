package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;

import java.util.ArrayList;
import java.util.List;

/**
 * 递归字符分块（通用兜底策略）。
 *
 * <p><b>两级切分</b>：
 * <ol>
 *   <li>先按段落（空行）切成段，段作为整体累积进分片——这样分片边界落在语义段落上，
 *       比纯字符切分更利于检索；</li>
 *   <li>单段超过最大长度时，再在该段内做字符级切分并保留重叠。</li>
 * </ol>
 *
 * <p><b>内容不丢</b>是本策略的核心保证：所有分片都是原文中连续区间的切片，
 * 相邻片之间是「重叠」而非「跳空」，任意位置的内容都能被完整覆盖。
 *
 * <p><b>最小分片长度</b>：尾部过小的分片在并入前一片后仍不超过上限时并入；
 * 若会超上限则保留为独立分片——<b>上限是硬约束</b>，宁可留一个小片也不越界。
 */
public class RecursiveCharacterChunker implements Chunker {

    /** 策略名称，落库到 {@code chunk_strategy}。 */
    public static final String STRATEGY_NAME = "recursive-character";

    /** 支持的文档类型：通用兜底。 */
    public static final String DOC_TYPE = "*";

    /** 段落分隔符。 */
    private static final String PARAGRAPH_SEPARATOR = "\n\n";

    @Override
    public List<Chunk> split(ParsedDocument document, ChunkerContext context) {
        if (document == null || document.content() == null || document.content().isBlank()) {
            return List.of();
        }
        String content = document.content();
        int maxLength = Math.max(1, context.maxChunkLength());
        int overlap = Math.min(Math.max(0, context.overlapLength()), maxLength - 1);
        int minLength = Math.max(0, context.minChunkLength());

        List<int[]> ranges = splitRanges(content, maxLength, overlap);
        mergeTinyTail(ranges, minLength, maxLength);

        List<Chunk> chunks = new ArrayList<>(ranges.size());
        for (int[] range : ranges) {
            String piece = content.substring(range[0], range[1]);
            if (piece.isBlank()) {
                continue;
            }
            chunks.add(new Chunk(piece, STRATEGY_NAME, document.docType(), "",
                    context.tenantId(), context.bizDomain(),
                    context.permissionTags(), context.aclGroups()));
        }
        return chunks;
    }

    @Override
    public String getSupportDocType() {
        return DOC_TYPE;
    }

    @Override
    public String getStrategyName() {
        return STRATEGY_NAME;
    }

    /**
     * 计算分片区间列表（相对原文的 [start, end)）。
     */
    private List<int[]> splitRanges(String content, int maxLength, int overlap) {
        List<int[]> ranges = new ArrayList<>();
        int currentStart = -1;
        int currentEnd = -1;

        for (int[] segment : paragraphRanges(content)) {
            int segmentLength = segment[1] - segment[0];
            if (segmentLength > maxLength) {
                // 段过大：先结算当前块，再对段内做字符级切分
                if (currentStart >= 0) {
                    ranges.add(new int[]{currentStart, currentEnd});
                    currentStart = -1;
                }
                ranges.addAll(charRanges(content, segment[0], segment[1], maxLength, overlap));
                continue;
            }
            if (currentStart < 0) {
                currentStart = segment[0];
                currentEnd = segment[1];
            } else if ((currentEnd - currentStart) + segmentLength <= maxLength) {
                // 并入当前块（区间连续，无缝拼接）
                currentEnd = segment[1];
            } else {
                ranges.add(new int[]{currentStart, currentEnd});
                currentStart = segment[0];
                currentEnd = segment[1];
            }
        }
        if (currentStart >= 0) {
            ranges.add(new int[]{currentStart, currentEnd});
        }
        return ranges;
    }

    /**
     * 段落区间列表：按空行分段，且<b>分隔符归属前一段</b>，
     * 因此各段首尾相接、拼接后能还原原文。
     */
    private List<int[]> paragraphRanges(String content) {
        List<int[]> ranges = new ArrayList<>();
        int length = content.length();
        int start = 0;
        int index = content.indexOf(PARAGRAPH_SEPARATOR);
        while (index >= 0) {
            int end = index + PARAGRAPH_SEPARATOR.length();
            ranges.add(new int[]{start, end});
            start = end;
            index = content.indexOf(PARAGRAPH_SEPARATOR, start);
        }
        if (start < length) {
            ranges.add(new int[]{start, length});
        }
        return ranges;
    }

    /**
     * 段内字符级切分：重叠而非跳空，保证内容不丢。
     */
    private List<int[]> charRanges(String content, int segmentStart, int segmentEnd,
                                   int maxLength, int overlap) {
        List<int[]> ranges = new ArrayList<>();
        int length = segmentEnd - segmentStart;
        int offset = 0;
        while (offset < length) {
            int end = Math.min(length, offset + maxLength);
            ranges.add(new int[]{segmentStart + offset, segmentStart + end});
            if (end >= length) {
                break;
            }
            offset = Math.max(offset + 1, end - overlap);
        }
        return ranges;
    }

    /**
     * 尾部过小的分片并入前一片——前提是合并后仍不超过上限。
     */
    private void mergeTinyTail(List<int[]> ranges, int minLength, int maxLength) {
        if (ranges.size() < 2 || minLength <= 0) {
            return;
        }
        int lastIndex = ranges.size() - 1;
        int[] last = ranges.get(lastIndex);
        int lastLength = last[1] - last[0];
        if (lastLength >= minLength) {
            return;
        }
        int[] previous = ranges.get(lastIndex - 1);
        int mergedLength = last[1] - previous[0];
        if (mergedLength > maxLength) {
            // 合并会越界：上限是硬约束，保留为独立小片
            return;
        }
        ranges.set(lastIndex - 1, new int[]{previous[0], last[1]});
        ranges.remove(lastIndex);
    }
}
