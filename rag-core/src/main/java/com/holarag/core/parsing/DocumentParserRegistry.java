package com.holarag.core.parsing;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 解析器注册表：按文档类型路由。
 *
 * <p><b>未匹配时拒绝而非兜底</b>：纯文本兜底会让二进制文件产生乱码正文，
 * 进而生成无意义的分片污染索引（design D2）。
 */
public class DocumentParserRegistry {

    private static final Logger log = LoggerFactory.getLogger(DocumentParserRegistry.class);

    private final List<DocumentParser> parsers;

    public DocumentParserRegistry(List<DocumentParser> parsers) {
        this.parsers = parsers == null ? List.of() : List.copyOf(parsers);
    }

    /**
     * 按文档类型解析出对应解析器。
     *
     * @throws ParseException 无匹配解析器时抛出，reason 为 {@code UNSUPPORTED_TYPE}
     */
    public DocumentParser resolve(String docType) {
        for (DocumentParser parser : parsers) {
            if (parser.supports(docType)) {
                return parser;
            }
        }
        log.warn("[ParserRegistry] 无匹配解析器 docType={}，拒绝解析", docType);
        throw new ParseException(ParseException.Reason.UNSUPPORTED_TYPE,
                "不支持的文档类型: " + docType);
    }

    /**
     * 注册表中的解析器数量。
     */
    public int size() {
        return parsers.size();
    }
}
