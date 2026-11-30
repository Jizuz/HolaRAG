package com.holarag.core.parsing;

/**
 * 解析失败。
 *
 * <p>解析失败时上层 SHALL 置 {@code doc_info.status=PARSE_FAILED} 并记录原因，
 * SHALL NOT 写入任何分片（README §2.1）。
 */
public class ParseException extends RuntimeException {

    /** 失败原因分类，便于上层区分处理。 */
    public enum Reason {
        /** 不支持的文档类型。 */
        UNSUPPORTED_TYPE,
        /** 解析过程出错。 */
        PARSE_ERROR,
        /** 清洗后正文为空（含扫描件无文本层）。 */
        EMPTY_CONTENT,
        /** 超出解析上限。 */
        LIMIT_EXCEEDED,
        /** 超时（抓取未在时限内完成）。 */
        TIMEOUT,
        /** 上游校验不通过（大小/类型/SSRF）。 */
        REJECTED
    }

    private final Reason reason;

    public ParseException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public ParseException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
