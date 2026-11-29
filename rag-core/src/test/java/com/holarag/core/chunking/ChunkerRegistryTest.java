package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 分块器注册表测试（TDD 红阶段，任务 4.1）。
 *
 * <p>关键行为：<b>未匹配到专用策略时 SHALL 使用兜底策略，不中断处理</b>——
 * 任何未被覆盖的文档类型（含格式误判、解析后重试）都应能被切分，
 * 否则整条入库链路会在此断掉。
 */
class ChunkerRegistryTest {

    @Test
    @DisplayName("按文档类型路由到对应策略")
    void routesByDocType() {
        ChunkerRegistry registry = new ChunkerRegistry(
                List.of(new StubChunker("markdown", "markdown-structure"),
                        new StubChunker("pdf", "pdf-chunker")),
                new StubChunker("*", "recursive-fallback"));

        Chunker chunker = registry.resolve("markdown");

        assertThat(chunker.getSupportDocType()).isEqualTo("markdown");
        assertThat(chunker.getStrategyName()).isEqualTo("markdown-structure");
    }

    @Test
    @DisplayName("未匹配时使用兜底策略，不抛异常中断")
    void unmatchedTypeUsesFallback() {
        ChunkerRegistry registry = new ChunkerRegistry(
                List.of(new StubChunker("markdown", "markdown-structure")),
                new StubChunker("*", "recursive-fallback"));

        assertThatCode(() -> registry.resolve("pdf")).doesNotThrowAnyException();
        assertThat(registry.resolve("pdf").getStrategyName()).isEqualTo("recursive-fallback");
    }

    @Test
    @DisplayName("策略名随分片落库")
    void strategyNameCarriedByChunk() {
        ChunkerRegistry registry = new ChunkerRegistry(
                List.of(new StubChunker("markdown", "markdown-structure")),
                new StubChunker("*", "recursive-fallback"));

        List<Chunk> chunks = registry.resolve("markdown").split(
                new ParsedDocument("markdown", "正文内容", Map.of(),
                        ParsedDocument.SourceType.FILE),
                context());

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).chunkStrategy()).isEqualTo("markdown-structure");
    }

    @Test
    @DisplayName("注册顺序不影响同类型路由的稳定性")
    void firstRegisteredWins() {
        Chunker first = new StubChunker("markdown", "first");
        Chunker second = new StubChunker("markdown", "second");
        ChunkerRegistry registry = new ChunkerRegistry(List.of(first, second),
                new StubChunker("*", "recursive-fallback"));

        assertThat(registry.resolve("markdown")).isSameAs(first);
    }

    private static ChunkerContext context() {
        return new ChunkerContext("t1", "tech", List.of("public"), List.of("g_rd"),
                500, 50, 100);
    }

    /** 固定产出单个分片的策略替身。 */
    static final class StubChunker implements Chunker {

        private final String docType;
        private final String strategyName;

        StubChunker(String docType, String strategyName) {
            this.docType = docType;
            this.strategyName = strategyName;
        }

        @Override
        public List<Chunk> split(ParsedDocument document, ChunkerContext context) {
            return List.of(new Chunk(document.content(), strategyName, document.docType(),
                    "", context.tenantId(), context.bizDomain(),
                    context.permissionTags(), context.aclGroups()));
        }

        @Override
        public String getSupportDocType() {
            return docType;
        }

        @Override
        public String getStrategyName() {
            return strategyName;
        }
    }
}
