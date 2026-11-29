package com.holarag.core.parsing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Tika 解析器与正文清洗测试（TDD 红阶段，任务 2.3）。
 *
 * <p>覆盖 README §2.1 的解析要求：多格式解析出正文、未知类型报错、
 * 清洗（空白标准化 / 控制字符过滤 / 页眉页脚去除）、清洗后为空视为失败。
 */
class TikaDocumentParserTest {

    private final TikaDocumentParser parser = new TikaDocumentParser();

    @Test
    @DisplayName("纯文本解析出正文")
    void parsesPlainText() {
        ParsedDocument parsed = parser.parse(
                source("notes.txt", "第一段正文。\n第二段正文。"), ParseContext.defaults());

        assertThat(parsed.content()).contains("第一段正文。").contains("第二段正文。");
        assertThat(parsed.sourceType()).isEqualTo(ParsedDocument.SourceType.FILE);
    }

    @Test
    @DisplayName("Markdown 解析出正文并保留标题")
    void parsesMarkdown() {
        ParsedDocument parsed = parser.parse(
                source("doc.md", "# 一级标题\n\n正文内容。\n"), ParseContext.defaults());

        assertThat(parsed.content()).contains("一级标题").contains("正文内容。");
    }

    @Test
    @DisplayName("HTML 解析出正文并剔除脚本样式")
    void parsesHtmlStrippingScript() {
        String html = "<html><head><style>.a{}</style><script>x()</script></head>"
                + "<body><p>可见正文</p></body></html>";

        ParsedDocument parsed = parser.parse(source("page.html", html), ParseContext.defaults());

        assertThat(parsed.content()).contains("可见正文");
        assertThat(parsed.content()).doesNotContain("x()").doesNotContain(".a{}");
    }

    @Test
    @DisplayName("未知类型报错并标注原因")
    void unknownTypeFails() {
        assertThatThrownBy(() -> parser.parse(
                source("bin.exe", "MZ\u0000\u0000"), ParseContext.defaults()))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("清洗后正文为空视为失败，不返回空白内容")
    void emptyContentIsFailure() {
        assertThatThrownBy(() -> parser.parse(
                source("blank.txt", "   \n\t  \n"), ParseContext.defaults()))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.EMPTY_CONTENT));
    }

    @Test
    @DisplayName("空白字符被标准化，控制字符被过滤")
    void cleansWhitespaceAndControlChars() {
        String raw = "第一段。\u0000\u0001\n\n\n第二段。";

        ParsedDocument parsed = parser.parse(source("c.txt", raw), ParseContext.defaults());

        assertThat(parsed.content()).doesNotContain("\u0000").doesNotContain("\u0001");
        assertThat(parsed.content()).doesNotContain("\n\n\n");
        assertThat(parsed.content()).contains("第一段。").contains("第二段。");
    }

    @Test
    @DisplayName("跨页重复出现的页眉页脚被去除，正文主体不变")
    void removesRepeatedHeaderFooter() {
        // 真实抽取结果：页眉页脚每页都出现，因此在文本中重复出现
        String withNoise = "机密文件页眉\n第一页正文。\n机密文件页脚\n"
                + "机密文件页眉\n第二页正文。\n机密文件页脚\n";

        ParsedDocument parsed = parser.parse(
                source("h.txt", withNoise), ParseContext.defaults());

        assertThat(parsed.content()).doesNotContain("机密文件页眉").doesNotContain("机密文件页脚");
        assertThat(parsed.content()).contains("第一页正文。").contains("第二页正文。");
    }

    @Test
    @DisplayName("正文中本就重复的短行不被误删（长行保护）")
    void repeatedShortBodyLineIsKept() {
        // 重复的正文行较长，不应被当作页眉页脚误删
        String body = "这是一段足够长的正文内容用于保护重复行不被误删处理。\n"
                + "这是一段足够长的正文内容用于保护重复行不被误删处理。\n";

        ParsedDocument parsed = parser.parse(source("b.txt", body), ParseContext.defaults());

        assertThat(parsed.content()).contains("这是一段足够长的正文内容用于保护重复行不被误删处理。");
    }

    @Test
    @DisplayName("解析产出文档类型与元数据")
    void producesDocTypeAndMetadata() {
        ParsedDocument parsed = parser.parse(
                source("notes.txt", "内容"), ParseContext.defaults());

        assertThat(parsed.docType()).isNotBlank();
        assertThat(parsed.metadata()).isNotNull();
    }

    private static DocumentSource source(String fileName, String content) {
        return new DocumentSource(fileName,
                new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8)));
    }
}
