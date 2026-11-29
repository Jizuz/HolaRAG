package com.holarag.core.parsing;

import org.apache.tika.detect.Detector;
import org.apache.tika.detect.DefaultDetector;
import org.apache.tika.io.TikaInputStream;
import org.apache.tika.metadata.Metadata;
import org.apache.tika.mime.MediaType;
import org.apache.tika.metadata.TikaCoreProperties;
import org.apache.tika.parser.AutoDetectParser;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import org.xml.sax.SAXException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 Apache Tika 的文件解析器。
 *
 * <p>一个依赖覆盖 PDF / Word / Excel / HTML / Markdown / 纯文本（design D1）。
 * 文档类型由 Tika 的 Detector 依据**内容特征**判定，不信任扩展名。
 *
 * <p><b>流式解析</b>：输入流经 {@link TikaInputStream} 包装后交给 Tika，
 * 全程不把整个文件读进内存——大文件解析的内存占用只与正文累积量相关，
 * 与文件大小无关（README §7.5 第 6 项）。
 *
 * <p><b>硬上限</b>：页数 / 单元格数 / 正文字节数超出即失败，由
 * {@link LimitingContentHandler} 在解析过程中拦截，不等解析完再判断。
 *
 * <p>解析失败一律抛 {@link ParseException}，上层据此置 {@code PARSE_FAILED}
 * 且**不写任何分片**（README §2.1）。
 */
public class TikaDocumentParser implements DocumentParser {

    private static final Logger log = LoggerFactory.getLogger(TikaDocumentParser.class);

    /**
     * 标记缓冲大小：Tika 的类型探测器会 mark 后读取若干字节再 reset，
     * 缓冲区太小会让 mark 失效。
     */
    private static final int MARK_BUFFER_SIZE = 64 * 1024;

    /** 受支持的文档类型（与上传白名单同词表）。 */
    private static final Set<String> SUPPORTED_DOC_TYPES =
            Set.of("pdf", "word", "excel", "html", "markdown", "text", "csv");

    private final AutoDetectParser parser = new AutoDetectParser();
    private final ContentCleaner cleaner = new ContentCleaner();
    /** 类型探测：依据内容特征（魔数），不信任扩展名。 */
    private final Detector detector = new DefaultDetector();

    @Override
    public ParsedDocument parse(DocumentSource source, ParseContext context) {
        ParseContext ctx = context == null ? ParseContext.defaults() : context;
        Metadata metadata = new Metadata();
        if (source.contentType() != null && !source.contentType().isBlank()) {
            metadata.set(Metadata.CONTENT_TYPE, source.contentType());
        }
        if (source.fileName() != null) {
            metadata.set(TikaCoreProperties.RESOURCE_NAME_KEY, source.fileName());
        }

        String detectedType;
        String rawContent;
        // 流式：类型探测与正文提取共用同一条流，全程不整文件读入内存
        try (TikaInputStream input = TikaInputStream.get(markable(source.stream()))) {
            // 先按内容特征（魔数）判定类型——不信任扩展名
            detectedType = detectType(input, metadata, source);
            LimitingContentHandler handler = new LimitingContentHandler(ctx);
            try {
                parser.parse(input, handler, metadata, new org.apache.tika.parser.ParseContext());
            } catch (SAXException | org.apache.tika.exception.TikaException | IOException e) {
                // 上限命中优先于解析器自己的异常：解析失败往往是上限触发后的连锁反应，
                // 而解析器包装异常时会把原因丢掉，只能靠标志位还原真相
                if (handler.limitExceeded()) {
                    throw handler.limitFailure();
                }
                throw e;
            }
            if (handler.limitExceeded()) {
                throw handler.limitFailure();
            }
            rawContent = handler.toString();
        } catch (ParseException e) {
            throw e;
        } catch (SAXException e) {
            // 上限类失败被包在 SAXException 里，取出原始原因
            ParseException limitFailure = unwrapParseException(e);
            if (limitFailure != null) {
                throw limitFailure;
            }
            log.warn("[TikaParser] 解析失败 file={}: {}", source.fileName(), rootMessage(e));
            throw new ParseException(ParseException.Reason.PARSE_ERROR,
                    "文档解析失败: " + rootMessage(e), e);
        } catch (org.apache.tika.exception.ZeroByteFileException e) {
            throw new ParseException(ParseException.Reason.EMPTY_CONTENT,
                    "文档内容为空", e);
        } catch (Exception e) {
            log.warn("[TikaParser] 解析失败 file={}: {}", source.fileName(), e.getMessage());
            throw new ParseException(ParseException.Reason.PARSE_ERROR,
                    "文档解析失败: " + e.getMessage(), e);
        }

        String content = cleaner.clean(rawContent);
        if (content.isEmpty()) {
            // 扫描件无文本层等场景：按失败处理，不写入空白分片
            throw new ParseException(ParseException.Reason.EMPTY_CONTENT,
                    "解析后正文为空（可能为扫描件无文本层，待 OCR）");
        }

        return new ParsedDocument(detectedType, content, extractMetadata(metadata),
                ParsedDocument.SourceType.FILE);
    }

    @Override
    public boolean supports(String docType) {
        return docType != null && !docType.isBlank();
    }

    /**
     * 确保输入流支持 mark/reset。
     *
     * <p>Tika 的类型探测器靠 mark/reset 回退到流首——不支持时必须先包一层
     * 带缓冲的流，否则「探测后解析」会从错误的位置开始。
     */
    private static InputStream markable(InputStream stream) {
        if (stream == null) {
            throw new ParseException(ParseException.Reason.REJECTED, "输入流为空");
        }
        if (stream.markSupported()) {
            return stream;
        }
        return new BufferedInputStream(stream, MARK_BUFFER_SIZE);
    }

    /**
     * 按内容特征（魔数）判定文档类型。
     *
     * <p>探测器会 mark/reset 流首，判定后流位置回到开头，可直接继续解析——
     * 这也是 Tika 自身的做法（AutoDetectParser 先探测再解析）。
     *
     * <p><b>不受支持的类型直接拒绝</b>：不按纯文本兜底——纯文本兜底会让二进制文件
     * 产生乱码正文，进而生成无意义的分片污染索引（design D2）。
     */
    private String detectType(InputStream input, Metadata metadata, DocumentSource source)
            throws IOException {
        MediaType mediaType = detector.detect(input, metadata);
        String detected = mediaType == null ? null : mediaType.getBaseType().toString();
        if (detected == null || detected.isBlank()) {
            detected = source.declaredType();
        }
        if (detected == null || detected.isBlank()) {
            throw new ParseException(ParseException.Reason.UNSUPPORTED_TYPE,
                    "无法识别文档类型: " + source.fileName());
        }
        String docType = normalizeDocType(detected);
        if (!SUPPORTED_DOC_TYPES.contains(docType)) {
            throw new ParseException(ParseException.Reason.UNSUPPORTED_TYPE,
                    "不支持的文档类型: " + docType);
        }
        return docType;
    }

    /**
     * 根因信息：解析异常往往被层层包裹，只看最外层 message 看不到真正原因。
     */
    private static String rootMessage(Throwable throwable) {
        Throwable current = throwable;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank() ? current.getClass().getSimpleName() : message;
    }

    /**
     * 从异常链中取出 {@link ParseException}（上限类失败被 SAX 层层包裹）。
     */
    private static ParseException unwrapParseException(Throwable throwable) {
        Throwable current = throwable;
        while (current != null) {
            if (current instanceof ParseException) {
                return (ParseException) current;
            }
            current = current.getCause() == current ? null : current.getCause();
        }
        return null;
    }

    /**
     * 把 Tika 的 MIME 类型归一为业务文档类型。
     */
    private String normalizeDocType(String mimeType) {
        String type = mimeType.toLowerCase();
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
        if (type.startsWith("text/")) {
            return "text";
        }
        if (type.contains("csv")) {
            return "csv";
        }
        return type;
    }

    /**
     * 提取解析元数据。
     */
    private Map<String, String> extractMetadata(Metadata metadata) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String name : metadata.names()) {
            String value = metadata.get(name);
            if (value != null && !value.isBlank()) {
                result.put(name, value);
            }
        }
        return result;
    }
}
