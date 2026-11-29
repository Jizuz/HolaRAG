package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

/**
 * 事务消息的 Broker 交互网关。
 *
 * <p>抽出这一层是为了让事务消息的<b>时序与结论</b>能在单元测试中验证，
 * 而不依赖真实 Broker。生产实现为 {@link RocketMqTxBrokerGateway}。
 */
public interface TxBrokerGateway {

    /**
     * 开启一个本地事务。
     */
    Transaction beginTransaction();

    /**
     * 发送半消息（对消费者不可见）。
     */
    void sendHalfMessage(Message message, Transaction transaction);

    /**
     * 通知 Broker 提交事务。
     */
    void commit(Transaction transaction);

    /**
     * 通知 Broker 回滚事务。
     */
    void rollback(Transaction transaction);
}
