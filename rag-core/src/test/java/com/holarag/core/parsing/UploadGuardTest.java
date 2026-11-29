package com.holarag.core.parsing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 上传校验测试（TDD 红阶段，任务 3.1）。
 *
 * <p>核心防护：<b>类型判定必须依据内容特征，不能只信扩展名</b>——
 * 把任意文件改名成 {@code .pdf} 不应被放行（README §7.1）。
 */
class UploadGuardTest {

    /** 白名单词表与内容嗅探的归一名称一致：pdf/markdown/text/csv/word/excel/html。 */
    private final UploadGuard guard = new UploadGuard(1024 * 1024,
            java.util.List.of("pdf", "markdown", "text", "csv", "word", "excel", "html"));

    @Test
    @DisplayName("超过大小上限被拒绝")
    void oversizedRejected() {
        byte[] content = new byte[2 * 1024 * 1024];
        java.util.Arrays.fill(content, (byte) 'a');

        assertThatCode(() -> guard.check("big.txt", content))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.REJECTED));
    }

    @Test
    @DisplayName("限额内的文件被受理")
    void withinLimitAccepted() {
        byte[] content = "普通文本内容".getBytes(StandardCharsets.UTF_8);

        assertThatCode(() -> guard.check("ok.txt", content)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("扩展名不在白名单被拒绝")
    void extensionNotAllowedRejected() {
        byte[] content = "任意内容".getBytes(StandardCharsets.UTF_8);

        assertThatCode(() -> guard.check("script.exe", content))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("扩展名伪装但内容特征不符被拒绝")
    void spoofedExtensionRejected() {
        // 内容是纯文本，却伪装成 .pdf
        byte[] content = "这其实是一段普通文本，不是 PDF。".getBytes(StandardCharsets.UTF_8);

        assertThatCode(() -> guard.check("fake.pdf", content))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("无扩展名但内容特征合法被受理")
    void noExtensionButValidContentAccepted() {
        byte[] content = "这是一段普通文本内容。".getBytes(StandardCharsets.UTF_8);

        assertThatCode(() -> guard.check("noextension", content)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("真实 PDF 的内容特征被识别为 pdf")
    void realPdfDetected() {
        byte[] content = minimalPdfBytes();

        String detected = guard.check("a.pdf", content);

        assertThat(detected).isEqualTo("pdf");
    }

    @Test
    @DisplayName("声明类型与内容特征不符一律拒绝（双向伪装）")
    void mismatchBetweenDeclaredAndDetectedRejected() {
        // 内容是 PDF，扩展名却写 txt → 同样是伪装
        byte[] content = minimalPdfBytes();

        assertThatCode(() -> guard.check("a.txt", content))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("纯文本族内类型差异不算伪装（Markdown 即纯文本）")
    void textFamilyMismatchAccepted() {
        // .md 文件内容被嗅探为 text/plain —— Markdown 本就是纯文本，不算伪装
        byte[] content = "# 标题\n\n正文。".getBytes(StandardCharsets.UTF_8);

        String detected = guard.check("a.md", content);

        assertThat(detected).isIn("text", "markdown");
    }

    /**
     * 构造一个最小可被识别为 PDF 的字节序列（%PDF- 文件头）。
     */
    private static byte[] minimalPdfBytes() {
        String header = "%PDF-1.4\n1 0 obj\n<< /Type /Catalog >>\nendobj\ntrailer\n<< /Root 1 0 R >>\n%%EOF\n";
        return header.getBytes(StandardCharsets.UTF_8);
    }
}
