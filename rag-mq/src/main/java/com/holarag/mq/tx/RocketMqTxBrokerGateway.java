package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 RocketMQ gRPC 客户端的事务消息网关。
 */
public class RocketMqTxBrokerGateway implements TxBrokerGateway, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(RocketMqTxBrokerGateway.class);

    private final Producer producer;

    public RocketMqTxBrokerGateway(String proxyEndpoint, String topic, TxLogStore txLogStore) {
        ClientConfiguration clientConfig = ClientConfiguration.newBuilder()
                .setEndpoints(proxyEndpoint)
                .build();
        ClientServiceProvider provider = ClientServiceProvider.loadService();
        try {
            this.producer = provider.newProducerBuilder()
                    .setClientConfiguration(clientConfig)
                    .setTopics(topic)
                    // 注册回查器：Broker 在收到本地事务结论前宕机时由它给出结论
                    .setTransactionChecker(new TxLogTransactionChecker(txLogStore))
                    .build();
        } catch (ClientException e) {
            throw new TxMessageSendException("创建 Producer 失败", e);
        }
    }

    @Override
    public Transaction beginTransaction() {
        try {
            return producer.beginTransaction();
        } catch (ClientException e) {
            throw new TxMessageSendException("开启事务失败", e);
        }
    }

    @Override
    public void sendHalfMessage(Message message, Transaction transaction) {
        try {
            producer.send(message, transaction);
        } catch (ClientException e) {
            throw new TxMessageSendException("半消息发送失败", e);
        }
    }

    @Override
    public void commit(Transaction transaction) {
        try {
            transaction.commit();
        } catch (ClientException e) {
            throw new TxMessageSendException("提交事务失败", e);
        }
    }

    @Override
    public void rollback(Transaction transaction) {
        try {
            transaction.rollback();
        } catch (ClientException e) {
            log.error("[TxGateway] 回滚事务失败: {}", e.getMessage());
        }
    }

    @Override
    public void close() throws java.io.IOException {
        try {
            producer.close();
        } catch (Exception e) {
            throw new java.io.IOException("关闭 Producer 失败", e);
        }
        log.info("[TxGateway] 已关闭");
    }
}
