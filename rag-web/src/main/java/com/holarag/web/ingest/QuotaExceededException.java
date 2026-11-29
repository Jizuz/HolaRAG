package com.holarag.web.ingest;

/**
 * 租户配额超限。
 *
 * <p>对应 HTTP 429；语义与网关的限流拒绝一致，但错误体是应用自己的契约。
 */
public class QuotaExceededException extends RuntimeException {

    public QuotaExceededException(String message) {
        super(message);
    }
}
