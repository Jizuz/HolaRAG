package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import java.util.List;

/**
 * 事务消息 Broker 网关替身：记录调用顺序，不触碰真实 Broker。
 */
class ProducerStub implements TxBrokerGateway {

    /** 记录的消息 keys，便于断言事务 ID 已写入。 */
    List<String> lastKeys = List.of();

    @Override
    public Transaction beginTransaction() {
        return null;
    }

    @Override
    public void sendHalfMessage(Message message, Transaction transaction) {
        if (message.getKeys() != null) {
            lastKeys = List.copyOf(message.getKeys());
        }
    }

    @Override
    public void commit(Transaction transaction) {
    }

    @Override
    public void rollback(Transaction transaction) {
    }
}
