package com.holarag.web.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.mq.consume.BaseMessageConsumer;
import com.holarag.mq.consume.VersionGuard;
import com.holarag.mq.idempotent.IdempotencyStore;
import com.holarag.mq.tx.TxMessagePayload;
import com.holarag.web.ingest.DocumentChangeHandler;

import org.apache.rocketmq.client.apis.message.MessageView;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档变更事件消费者：把事件交给入库流水线。
 *
 * <p><b>消费线程只做投递</b>：解析在 {@code ingestExecutor} 上进行，避免长任务占住
 * 消费线程导致不可见时长到期前无法完成、被无谓重投（design D7）。
 *
 * <p>投递失败（执行器队列满）时异常向上传播 → 消息<b>不被确认</b> → 交由 Broker 重投。
 */
public class DocumentChangeConsumer extends BaseMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(DocumentChangeConsumer.class);

    private DocumentChangeConsumer(String consumerGroup,
                                   String topic,
                                   int maxRetryTimes,
                                   IdempotencyStore idempotencyStore,
                                   VersionGuard versionGuard,
                                   Consumer<MessageView> acker,
                                   Consumer<MessageView> handler) {
        super(consumerGroup, topic, maxRetryTimes, idempotencyStore, versionGuard, acker, handler);
    }

    /**
     * 创建消费者。
     */
    public static DocumentChangeConsumer create(String consumerGroup,
                                                String topic,
                                                int maxRetryTimes,
                                                IdempotencyStore idempotencyStore,
                                                VersionGuard versionGuard,
                                                Consumer<MessageView> acker,
                                                ObjectMapper objectMapper,
                                                DocumentChangeHandler changeHandler) {
        Consumer<MessageView> handler = message -> handle(message, objectMapper, changeHandler);
        return new DocumentChangeConsumer(consumerGroup, topic, maxRetryTimes,
                idempotencyStore, versionGuard, acker, handler);
    }

    private static void handle(MessageView message,
                               ObjectMapper objectMapper,
                               DocumentChangeHandler changeHandler) {
        TxMessagePayload payload = parse(message, objectMapper);
        changeHandler.handle(payload)
                .whenComplete((result, error) -> {
                    if (error != null) {
                        // 解析失败已记入文档状态与任务表，这里只留痕
                        log.warn("[ChangeConsumer] 解析任务执行失败 docId={} reason={}",
                                payload.docId(), error.getMessage());
                    } else if (result != null) {
                        log.info("[ChangeConsumer] 解析任务完成 docId={} status={} chunks={}",
                                payload.docId(), result.status(), result.chunkCount());
                    }
                });
    }

    private static TxMessagePayload parse(MessageView message, ObjectMapper objectMapper) {
        ByteBuffer body = message.getBody();
        byte[] bytes = new byte[body.remaining()];
        body.get(bytes);
        try {
            return objectMapper.readValue(new String(bytes, StandardCharsets.UTF_8),
                    TxMessagePayload.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("事件报文解析失败: " + e.getMessage(), e);
        }
    }
}
