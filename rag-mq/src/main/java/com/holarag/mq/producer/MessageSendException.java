package com.holarag.mq.producer;

/**
 * 消息发送失败。
 */
public class MessageSendException extends RuntimeException {

    public MessageSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
