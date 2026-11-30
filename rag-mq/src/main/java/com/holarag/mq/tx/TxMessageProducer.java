package com.holarag.mq.tx;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RocketMQ 事务消息生产端。
 *
 * <p><b>时序</b>（README §2.5.1）：
 * <ol>
 *   <li>发送半消息——Broker 暂存，对消费者不可见；</li>
 *   <li>执行本地事务——业务写与 {@code tx_log} 写在<b>同一 MySQL 事务</b>内；</li>
 *   <li>本地事务提交则通知 Broker COMMIT，回滚则 ROLLBACK。</li>
 * </ol>
 *
 * <p>若在 ② 与 ③ 之间宕机，Broker 会发起事务回查，
 * 由 {@link TxLogTransactionChecker} 依据 {@code tx_log} 给出结论。
 *
 * <p><b>注意</b>：事务消息不支持延时消息与批量消息，延迟重投须走普通消息。
 */
public class TxMessageProducer {

    private static final Logger log = LoggerFactory.getLogger(TxMessageProducer.class);

    private final TxBrokerGateway gateway;
    private final ObjectMapper objectMapper;
    private final String topic;

    public TxMessageProducer(TxBrokerGateway gateway, String topic, ObjectMapper objectMapper) {
        this.gateway = gateway;
        this.topic = topic;
        this.objectMapper = objectMapper;
    }

    /**
     * 以事务消息投递一个文档变更事件。
     *
     * @param payload          事件载荷
     * @param localTransaction 本地事务；入参为本次事务 ID（<b>必须用它写 tx_log 的 tx_id</b>，
     *                         否则回查按消息 key 找不到记录，只能永远返回 UNKNOWN），
     *                         返回 true 表示提交，false 表示回滚
     * @return 事务 ID（同时写入消息 keys，供回查定位）
     */
    public String sendInTransaction(TxMessagePayload payload, Function<String, Boolean> localTransaction) {
        String txId = UUID.randomUUID().toString();
        Message message = buildMessage(payload, txId);

        Transaction transaction = gateway.beginTransaction();
        // 半消息发送失败 → 本地事务不执行，业务数据不产生，无半提交问题
        gateway.sendHalfMessage(message, transaction);

        boolean committed;
        try {
            committed = Boolean.TRUE.equals(localTransaction.apply(txId));
        } catch (RuntimeException e) {
            // 本地事务抛异常 → 事务实际已回滚，必须通知 Broker 回滚。
            // 不回滚的话半消息会一直挂在 Broker 上被反复回查，
            // 而回查因查不到 tx_log 只能返回未定，最终消息被静默丢弃。
            gateway.rollback(transaction);
            log.warn("[TxProducer] 本地事务异常，消息已回滚 txId={} docId={}: {}",
                    txId, payload.docId(), e.getMessage());
            throw e;
        }
        if (committed) {
            gateway.commit(transaction);
            log.info("[TxProducer] 事务消息已提交 txId={} docId={} version={}",
                    txId, payload.docId(), payload.version());
        } else {
            gateway.rollback(transaction);
            log.warn("[TxProducer] 本地事务回滚，消息撤销 txId={} docId={}", txId, payload.docId());
        }
        return txId;
    }

    private Message buildMessage(TxMessagePayload payload, String txId) {
        byte[] body;
        try {
            body = objectMapper.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new TxMessageSendException("事件序列化失败", e);
        }
        return ClientServiceProvider.loadService()
                .newMessageBuilder()
                .setTopic(topic)
                .setTag(payload.operation())
                // tx_id 写入 keys：Broker 回查时据此定位 tx_log 记录
                .setKeys(txId)
                .setBody(body)
                .build();
    }
}
