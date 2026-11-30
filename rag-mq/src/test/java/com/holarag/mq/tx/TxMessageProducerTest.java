package com.holarag.mq.tx;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 事务消息生产端语义测试（TDD 红阶段）。
 *
 * <p>不连接真实 Broker：把「发送半消息」「执行本地事务」「提交/回滚」三步的
 * 顺序与结果抽成可替换的协作者，验证时序与结论的正确性。
 */
class TxMessageProducerTest {

    @Test
    @DisplayName("本地事务提交时消息被提交")
    void localCommitCommitsMessage() {
        // Given 一个记录调用顺序的发送器
        RecordingSender sender = new RecordingSender();
        TxMessageProducer producer = new TxMessageProducer(sender, "topic-1", new ObjectMapper());
        AtomicBoolean localTransactionCalled = new AtomicBoolean(false);

        // When 以返回 true 的本地事务投递
        String txId = producer.sendInTransaction(
                new TxMessagePayload("doc-1", "t1", 1L, TxMessagePayload.OP_UPSERT),
                tx -> {
                    localTransactionCalled.set(true);
                    return true;
                });

        // Then 半消息先发、本地事务后执行、最终提交
        assertThat(sender.steps).containsExactly("sendHalfMessage", "commit");
        assertThat(localTransactionCalled).isTrue();
        assertThat(txId).isNotBlank();
    }

    @Test
    @DisplayName("本地事务回滚时消息被回滚")
    void localRollbackRollsBackMessage() {
        RecordingSender sender = new RecordingSender();
        TxMessageProducer producer = new TxMessageProducer(sender, "topic-1", new ObjectMapper());

        producer.sendInTransaction(
                new TxMessagePayload("doc-1", "t1", 1L, TxMessagePayload.OP_UPSERT),
                tx -> false);

        assertThat(sender.steps).containsExactly("sendHalfMessage", "rollback");
    }

    @Test
    @DisplayName("半消息发送失败时不执行本地事务")
    void halfMessageFailureSkipsLocalTransaction() {
        RecordingSender sender = new RecordingSender();
        sender.failOnSend = true;
        TxMessageProducer producer = new TxMessageProducer(sender, "topic-1", new ObjectMapper());
        AtomicBoolean localTransactionCalled = new AtomicBoolean(false);

        assertThatThrownBy(() -> producer.sendInTransaction(
                new TxMessagePayload("doc-1", "t1", 1L, TxMessagePayload.OP_UPSERT),
                tx -> {
                    localTransactionCalled.set(true);
                    return true;
                }))
                .isInstanceOf(TxMessageSendException.class);

        // 本地事务未执行 → 业务数据不产生，无半提交
        assertThat(localTransactionCalled).isFalse();
    }

    @Test
    @DisplayName("本地事务抛异常时消息被回滚")
    void localTransactionExceptionRollsBackMessage() {
        RecordingSender sender = new RecordingSender();
        TxMessageProducer producer = new TxMessageProducer(sender, "topic-1", new ObjectMapper());

        assertThatThrownBy(() -> producer.sendInTransaction(
                new TxMessagePayload("doc-1", "t1", 1L, TxMessagePayload.OP_UPSERT),
                tx -> {
                    throw new IllegalStateException("本地事务失败");
                }))
                .isInstanceOf(IllegalStateException.class);

        // 半消息必须被回滚：否则它会一直挂在 Broker 上被反复回查直至被丢弃
        assertThat(sender.steps).containsExactly("sendHalfMessage", "rollback");
    }

    @Test
    @DisplayName("消息 keys 携带事务 ID，供回查定位")
    void messageKeysCarryTxId() {
        RecordingSender sender = new RecordingSender();
        TxMessageProducer producer = new TxMessageProducer(sender, "topic-1", new ObjectMapper());

        String txId = producer.sendInTransaction(
                new TxMessagePayload("doc-1", "t1", 1L, TxMessagePayload.OP_UPSERT),
                tx -> true);

        assertThat(sender.lastKeys).containsExactly(txId);
    }

    /**
     * 记录发送过程的发送器替身。
     */
    static final class RecordingSender extends ProducerStub {
        final List<String> steps = new java.util.ArrayList<>();
        boolean failOnSend;

        @Override
        public void sendHalfMessage(org.apache.rocketmq.client.apis.message.Message message,
                                    org.apache.rocketmq.client.apis.producer.Transaction transaction) {
            steps.add("sendHalfMessage");
            if (failOnSend) {
                throw new TxMessageSendException("半消息发送失败", new RuntimeException("broker down"));
            }
            super.sendHalfMessage(message, transaction);
        }

        @Override
        public void commit(org.apache.rocketmq.client.apis.producer.Transaction transaction) {
            steps.add("commit");
        }

        @Override
        public void rollback(org.apache.rocketmq.client.apis.producer.Transaction transaction) {
            steps.add("rollback");
        }
    }
}
