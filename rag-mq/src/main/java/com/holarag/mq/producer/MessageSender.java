package com.holarag.mq.producer;

/**
 * 普通消息发送（<b>非事务消息</b>）。
 *
 * <p>与 {@code TxMessageProducer} 的分工：事务消息用于「本地事务结论必须可回查」的场景；
 * 分片索引事件是「尽力投递 + 幂等」，用普通消息即可（事务消息不支持批量与延时，
 * 而失败重投恰恰需要延时）。
 */
public interface MessageSender {

    /**
     * 发送一条消息。
     *
     * @param topic 主题
     * @param tag   标签（消费者据此区分消息形状）
     * @param body  消息体（JSON）
     */
    void send(String topic, String tag, String body);
}
