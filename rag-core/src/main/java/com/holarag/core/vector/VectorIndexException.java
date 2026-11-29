package com.holarag.core.vector;

/**
 * 向量索引访问失败。
 *
 * <p>抛出即触发检索链路的降级（关键词通路继续服务），不直接暴露给调用方。
 */
public class VectorIndexException extends RuntimeException {

    public VectorIndexException(String message) {
        super(message);
    }

    public VectorIndexException(String message, Throwable cause) {
        super(message, cause);
    }
}
