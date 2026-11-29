package com.holarag.web.embedding;

/**
 * Embedding 服务不可用。
 *
 * <p>抛出即触发向量通路降级（关键词通路继续服务）。
 */
public class EmbeddingException extends RuntimeException {

    public EmbeddingException(String message) {
        super(message);
    }

    public EmbeddingException(String message, Throwable cause) {
        super(message, cause);
    }
}
