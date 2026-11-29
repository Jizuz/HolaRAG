package com.holarag.core.parsing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 解析器注册表测试（TDD 红阶段，任务 2.1）。
 *
 * <p>关键行为：<b>未匹配到解析器时 SHALL 拒绝，而非按纯文本兜底</b>——
 * 纯文本兜底会让二进制文件产生乱码正文，进而生成无意义的分片污染索引。
 */
class DocumentParserRegistryTest {

    @Test
    @DisplayName("按文档类型路由到对应解析器")
    void routesByDocType() {
        DocumentParserRegistry registry = new DocumentParserRegistry(List.of(
                new StubParser("pdf"), new StubParser("md")));

        DocumentParser parser = registry.resolve("pdf");

        assertThat(parser).isNotNull();
        assertThat(parser.supports("pdf")).isTrue();
        assertThat(parser.supports("md")).isFalse();
    }

    @Test
    @DisplayName("未匹配到解析器时拒绝，不按纯文本兜底")
    void unmatchedTypeIsRejected() {
        DocumentParserRegistry registry = new DocumentParserRegistry(List.of(
                new StubParser("pdf")));

        assertThatThrownBy(() -> registry.resolve("exe"))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.UNSUPPORTED_TYPE));
    }

    @Test
    @DisplayName("空注册表时任何类型都被拒绝")
    void emptyRegistryRejectsEverything() {
        DocumentParserRegistry registry = new DocumentParserRegistry(List.of());

        assertThatThrownBy(() -> registry.resolve("md"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("解析器按注册顺序优先命中先注册者")
    void firstRegisteredWins() {
        DocumentParser first = new StubParser("md");
        DocumentParser second = new StubParser("md");
        DocumentParserRegistry registry = new DocumentParserRegistry(List.of(first, second));

        assertThat(registry.resolve("md")).isSameAs(first);
    }

    /** 只声明支持类型的解析器替身。 */
    static final class StubParser implements DocumentParser {

        private final String docType;

        StubParser(String docType) {
            this.docType = docType;
        }

        @Override
        public ParsedDocument parse(DocumentSource source, ParseContext context) {
            return new ParsedDocument(docType, "正文", java.util.Map.of(),
                    ParsedDocument.SourceType.FILE);
        }

        @Override
        public boolean supports(String docType) {
            return docType.equals(this.docType);
        }
    }
}
