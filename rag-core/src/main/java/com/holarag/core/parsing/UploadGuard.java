package com.holarag.core.parsing;

import org.apache.tika.detect.DefaultDetector;
import org.apache.tika.detect.Detector;
import org.apache.tika.metadata.Metadata;

import java.io.ByteArrayInputStream;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 上传文件校验：大小、类型白名单、<b>内容特征（魔数）</b>。
 *
 * <p><b>类型判定以内容特征为准</b>（design D9）：扩展名可被任意改名伪装，
 * 只信扩展名会让伪装文件绕过校验。扩展名仅作<b>快速拒绝</b>的预筛，
 * 最终类型以 Tika Detector 的检测结果为准。
 */
public class UploadGuard {

    private static final Logger log = LoggerFactory.getLogger(UploadGuard.class);

    private final long maxSizeBytes;
    private final List<String> allowedDocTypes;
    private final Detector detector = new DefaultDetector();

    /** 纯文本族：Markdown / 纯文本 / CSV 互为兼容，内容嗅探结果不同不算伪装。 */
    private static final java.util.Set<String> TEXT_FAMILY = java.util.Set.of("text", "markdown", "csv");

    public UploadGuard(long maxSizeBytes, List<String> allowedDocTypes) {
        this.maxSizeBytes = maxSizeBytes;
        this.allowedDocTypes = allowedDocTypes.stream()
                .map(t -> t.toLowerCase(Locale.ROOT))
                .toList();
    }

    /**
     * 文件大小上限（字节）。
     */
    public long maxSizeBytes() {
        return maxSizeBytes;
    }

    /**
     * 校验上传文件。
     *
     * @param fileName 文件名
     * @param content  文件内容
     * @return 依据<b>内容特征</b>判定的文档类型
     * @throws ParseException 校验不通过（超限 / 类型不在白名单）
     */
    public String check(String fileName, byte[] content) {
        if (content == null) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE,
                    "文件内容为空");
        }
        if (content.length > maxSizeBytes) {
            throw new UploadRejectedException(UploadRejectedException.Kind.TOO_LARGE,
                    "文件大小超过上限: " + content.length + " > " + maxSizeBytes);
        }

        String extensionType = typeFromExtension(fileName);

        // 扩展名存在但不认识 → 直接拒绝（不进入内容嗅探）
        if (extensionType == null && hasExtension(fileName)) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNSUPPORTED_TYPE,
                    "不支持的文件扩展名: " + fileName);
        }
        // 扩展名认识但不在白名单 → 快速拒绝
        if (extensionType != null && !allowedDocTypes.contains(extensionType)) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNSUPPORTED_TYPE,
                    "不支持的文件类型: " + extensionType);
        }

        String detectedType = detectByContent(content);
        if (detectedType == null) {
            throw new UploadRejectedException(UploadRejectedException.Kind.UNRECOGNIZABLE,
                    "无法识别文件类型: " + fileName);
        }
        if (!allowedDocTypes.contains(detectedType)) {
            log.warn("[UploadGuard] 文件类型不在白名单 file={} detected={} declared={}",
                    fileName, detectedType, extensionType);
            throw new UploadRejectedException(UploadRejectedException.Kind.UNSUPPORTED_TYPE,
                    "不支持的文件类型: " + detectedType);
        }

        // 声明类型与内容特征不符 → 伪装，拒绝。
        // 例外：纯文本族（text/markdown/csv）互为兼容——Markdown 本就是纯文本，
        // 用内容嗅探判成 text 不构成伪装。
        if (extensionType != null && !extensionType.equals(detectedType)
                && !(isTextFamily(extensionType) && isTextFamily(detectedType))) {
            log.warn("[UploadGuard] 扩展名与内容特征不符（疑似伪装） file={} declared={} detected={}",
                    fileName, extensionType, detectedType);
            throw new UploadRejectedException(UploadRejectedException.Kind.SPOOFED,
                    "文件扩展名与内容特征不符: " + extensionType + " ≠ " + detectedType);
        }
        return detectedType;
    }

    /**
     * 纯文本族：Markdown / 纯文本 / CSV 互为兼容。
     */
    private static boolean isTextFamily(String docType) {
        return TEXT_FAMILY.contains(docType);
    }

    /**
     * 文件名是否带扩展名。
     */
    private static boolean hasExtension(String fileName) {
        if (fileName == null) {
            return false;
        }
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot < fileName.length() - 1;
    }

    /**
     * 依据内容特征（魔数）判定类型。
     */
    private String detectByContent(byte[] content) {
        try {
            Metadata metadata = new Metadata();
            var mediaType = detector.detect(new ByteArrayInputStream(content), metadata);
            if (mediaType == null) {
                return null;
            }
            return normalize(mediaType.getBaseType().toString());
        } catch (Exception e) {
            log.warn("[UploadGuard] 内容类型探测失败: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 由扩展名推断类型，仅用于快速预筛；无法推断时返回 null（交由内容嗅探决定）。
     */
    private String typeFromExtension(String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        return switch (fileName.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "pdf" -> "pdf";
            case "md", "markdown" -> "markdown";
            case "txt" -> "text";
            case "csv" -> "csv";
            case "doc", "docx" -> "word";
            case "xls", "xlsx" -> "excel";
            case "html", "htm" -> "html";
            default -> null;
        };
    }

    /**
     * 把 MIME 类型归一为业务文档类型。
     */
    private String normalize(String mimeType) {
        String type = mimeType.toLowerCase(Locale.ROOT);
        if (type.startsWith("application/pdf")) {
            return "pdf";
        }
        if (type.contains("wordprocessingml") || type.contains("msword")
                || type.contains("opendocument.text")) {
            return "word";
        }
        if (type.contains("spreadsheet") || type.contains("ms-excel")
                || type.contains("opendocument.spreadsheet")) {
            return "excel";
        }
        if (type.contains("html")) {
            return "html";
        }
        if (type.contains("markdown")) {
            return "markdown";
        }
        if (type.contains("csv")) {
            return "csv";
        }
        if (type.startsWith("text/")) {
            return "text";
        }
        return null;
    }
}
