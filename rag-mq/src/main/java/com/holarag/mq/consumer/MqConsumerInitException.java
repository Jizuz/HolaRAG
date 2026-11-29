package com.holarag.mq.consumer;

/**
 * 消费者初始化失败。
 *
 * <p>启动器捕获该异常并跳过该消费者，**不让应用启动失败**——
 * MQ 暂时不可用不应导致整个应用无法启动。
 */
public class MqConsumerInitException extends RuntimeException {

    public MqConsumerInitException(String message, Throwable cause) {
        super(message, cause);
    }
}
