package com.holarag.web.embedding;

/**
 * Embedding 调用的<b>传输层</b>失败（连接被拒、读超时、连接中断）。
 *
 * <p><b>为什么要单独一个类型</b>：重试只对「换个时间可能就成功」的失败有意义。
 * 传输层失败属于这一类；而「api-key 被封禁」「模型名写错」这类确定性失败重试再多次
 * 也还是同样的结果，重试只会白白拖慢请求并放大对上游的压力。
 *
 * <p>既有实现把 {@code IOException} 包进 {@link EmbeddingException}，
 * 于是配置里写的 {@code retryExceptions: [java.io.IOException]} <b>永远匹配不上</b>——
 * 重试形同虚设。本类把「可重试」这件事表达在类型上，配置直接指向它即可。
 */
public class EmbeddingTransportException extends EmbeddingException {

    public EmbeddingTransportException(String message, Throwable cause) {
        super(message, cause);
    }
}
