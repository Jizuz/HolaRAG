package com.holarag.core.keyword;

/**
 * ES 访问异常（网络、索引不存在、查询错误等）。
 *
 * <p>检索链路捕获该异常后降级为纯向量召回。
 */
public class EsAccessException extends RuntimeException {

    public EsAccessException(String message, Throwable cause) {
        super(message, cause);
    }
}
