package com.holarag.mq.tx;

/**
 * 事务消息发送失败。
 *
 * <p>半消息发送失败时抛出——此时本地事务不执行，业务数据不产生，
 * 因此不存在「消息已发但数据没写」的不一致。
 */
public class TxMessageSendException extends RuntimeException {

    public TxMessageSendException(String message, Throwable cause) {
        super(message, cause);
    }
}
