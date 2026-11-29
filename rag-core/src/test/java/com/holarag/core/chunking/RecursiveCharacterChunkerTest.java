package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 递归字符分块测试（TDD 红阶段，任务 4.5）。
 *
 * <p>四条保证：超长切多片且不超上限、短文本只出一片、相邻片有重叠、
 * <b>拼接可还原原文不丢内容</b>——最后一条最关键：丢内容会让检索召回残缺片段。
 */
class RecursiveCharacterChunkerTest {

    private final RecursiveCharacterChunker chunker = new RecursiveCharacterChunker();

    @Test
    @DisplayName("超长正文被切分为多片且不超过最大长度")
    void splitsLongContentWithinLimit() {
        String content = "文".repeat(1200);

        List<Chunk> chunks = chunker.split(document(content), context(500, 50, 100));

        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(c -> assertThat(c.content().length()).isLessThanOrEqualTo(500));
    }

    @Test
    @DisplayName("短正文只产出一个分片")
    void shortContentProducesSingleChunk() {
        List<Chunk> chunks = chunker.split(document("很短的一段正文。"), context(500, 50, 100));

        assertThat(chunks).hasSize(1);
        assertThat(chunks.get(0).content()).isEqualTo("很短的一段正文。");
    }

    @Test
    @DisplayName("相邻分片存在重叠内容")
    void adjacentChunksOverlap() {
        String content = "abcdefghij".repeat(100);

        List<Chunk> chunks = chunker.split(document(content), context(100, 20, 10));

        assertThat(chunks.size()).isGreaterThan(1);
        // 首片尾部与次片头部有重叠
        String tailOfFirst = chunks.get(0).content();
        String headOfSecond = chunks.get(1).content();
        String tail = tailOfFirst.substring(Math.max(0, tailOfFirst.length() - 10));
        assertThat(headOfSecond).startsWith(tail);
    }

    @Test
    @DisplayName("分片拼接可还原原文，不丢内容")
    void chunksConcatenateBackToOriginal() {
        // 用非周期内容：周期串（如 "abcdefghij" 重复）会让「最长公共后缀/前缀」
        // 启发式误判重叠长度，使还原断言失真
        String content = nonPeriodicContent(1500);

        List<Chunk> chunks = chunker.split(document(content), context(100, 20, 10));

        StringBuilder rebuilt = new StringBuilder();
        for (Chunk chunk : chunks) {
            rebuilt.append(chunk.content());
        }
        // 去掉重叠部分后应等于原文：逐片消费「去掉重叠后的新增部分」
        StringBuilder consumed = new StringBuilder();
        int cursor = 0;
        for (Chunk chunk : chunks) {
            String body = chunk.content();
            if (cursor == 0) {
                consumed.append(body);
                cursor = body.length();
                continue;
            }
            int overlap = 0;
            for (int size = Math.min(cursor, body.length()); size > 0; size--) {
                if (consumed.substring(cursor - size).equals(body.substring(0, size))) {
                    overlap = size;
                    break;
                }
            }
            consumed.append(body.substring(overlap));
            cursor = consumed.length();
        }
        assertThat(consumed.toString()).isEqualTo(content);
    }

    @Test
    @DisplayName("尾部不足最小长度的分片并入前一片")
    void tinyTailMergedIntoPrevious() {
        // 首段 250 字符 > 上限 200 → 段内字符级切分；末段仅 10 字符 < 最小长度 50，
        // 并入前一片后为 110 ≤ 200，故应被合并
        String content = "x".repeat(250) + "\n\n" + "y".repeat(10);

        List<Chunk> chunks = chunker.split(document(content), context(200, 50, 50));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).content().length())
                .as("尾部小片应并入前一片")
                .isGreaterThanOrEqualTo(50);
        assertThat(chunks.get(1).content()).endsWith("y".repeat(10));
    }

    @Test
    @DisplayName("并入会超上限时保留为独立小片——上限是硬约束")
    void tinyTailKeptWhenMergeWouldExceedLimit() {
        // 前一段恰好占满上限 198+2=200，末段 10 字符；合并会到 210 > 200 → 保留独立
        String content = "x".repeat(198) + "\n\n" + "y".repeat(10);

        List<Chunk> chunks = chunker.split(document(content), context(200, 50, 50));

        assertThat(chunks).hasSize(2);
        assertThat(chunks.get(1).content()).isEqualTo("y".repeat(10));
        assertThat(chunks).allSatisfy(c -> assertThat(c.content().length()).isLessThanOrEqualTo(200));
    }

    @Test
    @DisplayName("分片携带策略名与权限字段")
    void carriesMetadata() {
        List<Chunk> chunks = chunker.split(document("正文内容。"), context(500, 50, 100));

        Chunk chunk = chunks.get(0);
        assertThat(chunk.chunkStrategy()).isEqualTo("recursive-character");
        assertThat(chunk.hasCompletePermissionFields()).isTrue();
    }

    @Test
    @DisplayName("空白文档产出空分片列表")
    void blankDocumentYieldsNoChunks() {
        assertThat(chunker.split(document("  \n \n "), context(500, 50, 100))).isEmpty();
    }

    /**
     * 生成非周期性内容：连续编号拼接，避免周期串造成的公共前后缀误判。
     */
    private static String nonPeriodicContent(int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) {
            sb.append(String.format("%04d", i));
        }
        return sb.toString();
    }

    private static ParsedDocument document(String content) {
        return new ParsedDocument("text", content, Map.of(), ParsedDocument.SourceType.FILE);
    }

    private static ChunkerContext context(int max, int overlap, int min) {
        return new ChunkerContext("t1", "tech", List.of("public"), List.of("g_rd"),
                max, overlap, min);
    }
}
