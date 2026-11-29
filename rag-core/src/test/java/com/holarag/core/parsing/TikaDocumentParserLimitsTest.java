package com.holarag.core.parsing;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 解析上限与流式化测试（TDD 红阶段，任务 5.4）。
 *
 * <p>大文档必须被硬边界拦住，而不是把堆内存吃光：
 * <ul>
 *   <li>页数上限（PDF）；</li>
 *   <li>单元格数上限（Excel）；</li>
 *   <li>正文字节数上限；</li>
 *   <li>解析走流式——不把整个文件一次性读进内存。</li>
 * </ul>
 */
class TikaDocumentParserLimitsTest {

    private final TikaDocumentParser parser = new TikaDocumentParser();

    @Test
    @DisplayName("页数超过上限按失败处理，并说明超的是页数")
    void pageLimitExceededIsFailure() throws IOException {
        byte[] pdf = pdfWithPages(6);

        assertThatThrownBy(() -> parser.parse(
                new DocumentSource("big.pdf", new ByteArrayInputStream(pdf)),
                new ParseContext(3, 0, 0)))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.LIMIT_EXCEEDED))
                .satisfies(e -> assertThat(e.getMessage()).contains("页数"));
    }

    @Test
    @DisplayName("页数未超上限时正常解析")
    void withinPageLimitParses() throws IOException {
        byte[] pdf = pdfWithPages(2);

        assertThatCode(() -> parser.parse(
                new DocumentSource("small.pdf", new ByteArrayInputStream(pdf)),
                new ParseContext(10, 0, 0)))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("单元格数超过上限按失败处理，并说明超的是单元格")
    void cellLimitExceededIsFailure() throws IOException {
        byte[] excel = excelWithCells(10, 10);

        assertThatThrownBy(() -> parser.parse(
                new DocumentSource("big.xlsx", new ByteArrayInputStream(excel)),
                new ParseContext(0, 20, 0)))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.LIMIT_EXCEEDED))
                .satisfies(e -> assertThat(e.getMessage()).contains("单元格"));
    }

    @Test
    @DisplayName("正文字节数超过上限按失败处理")
    void contentLimitExceededIsFailure() {
        String content = "长".repeat(2000);

        assertThatThrownBy(() -> parser.parse(
                new DocumentSource("long.txt",
                        new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))),
                new ParseContext(0, 0, 100)))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.LIMIT_EXCEEDED));
    }

    @Test
    @DisplayName("解析是流式的——不会把整个文件一次性读进内存")
    void parsingIsStreaming() {
        // readAllBytes 被显式禁用：一旦实现退化为「整文件读入内存」，用例立刻失败
        InputStream stream = new ByteArrayInputStream(
                "流式解析的正文内容".getBytes(StandardCharsets.UTF_8)) {
            @Override
            public byte[] readAllBytes() {
                throw new UnsupportedOperationException("解析不应一次性读入全部字节");
            }
        };

        ParsedDocument parsed = parser.parse(
                new DocumentSource("s.txt", stream), ParseContext.defaults());

        assertThat(parsed.content()).contains("流式解析的正文内容");
    }

    // ---------- 夹具 ----------

    /**
     * 造一个指定页数的 PDF（每页带可见文字）。
     */
    private static byte[] pdfWithPages(int pages) throws IOException {
        try (PDDocument document = new PDDocument()) {
            for (int i = 0; i < pages; i++) {
                PDPage page = new PDPage();
                document.addPage(page);
                try (PDPageContentStream content =
                             new PDPageContentStream(document, page)) {
                    content.beginText();
                    content.setFont(PDType1Font.HELVETICA, 12);
                    content.newLineAtOffset(72, 700);
                    content.showText("Page " + (i + 1));
                    content.endText();
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            document.save(out);
            return out.toByteArray();
        }
    }

    /**
     * 造一个指定行列数的 Excel。
     */
    private static byte[] excelWithCells(int rows, int columns) throws IOException {
        try (XSSFWorkbook workbook = new XSSFWorkbook()) {
            Sheet sheet = workbook.createSheet("data");
            for (int r = 0; r < rows; r++) {
                Row row = sheet.createRow(r);
                for (int c = 0; c < columns; c++) {
                    row.createCell(c).setCellValue("值" + r + "-" + c);
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            workbook.write(out);
            return out.toByteArray();
        }
    }
}
