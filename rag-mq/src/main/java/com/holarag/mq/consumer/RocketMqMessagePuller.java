package com.holarag.mq.consumer;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientException;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.consumer.FilterExpression;
import org.apache.rocketmq.client.apis.consumer.SimpleConsumer;
import org.apache.rocketmq.client.apis.message.MessageView;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 RocketMQ gRPC SimpleConsumer 的拉取实现。
 *
 * <p><b>订阅表达式必须在 build() 之前设置</b>——gRPC 客户端会在 build() 时校验
 * subscriptionExpressions，顺序反了会直接抛异常。
 */
public class RocketMqMessagePuller implements MessagePuller {

    private static final Logger log = LoggerFactory.getLogger(RocketMqMessagePuller.class);

    /**
     * 长轮询等待时长。
     *
     * <p><b>必须设置</b>：RocketMQ 5.x 的 SimpleConsumer 在 build() 时校验
     * awaitDuration，未设置直接抛「awaitDuration has not been set yet」。
     * 取 5 秒：既能让 broker 攒一批消息再推，又不至于让消费线程长时间挂在一次拉取上。
     */
    private static final Duration AWAIT_DURATION = Duration.ofSeconds(5);

    private final SimpleConsumer simpleConsumer;

    public RocketMqMessagePuller(String proxyEndpoint,
                                 String topic,
                                 String consumerGroup,
                                 String tagExpression) {
        ClientConfiguration clientConfig = ClientConfiguration.newBuilder()
                .setEndpoints(proxyEndpoint)
                .build();

        FilterExpression filterExpression = "*".equals(tagExpression)
                ? FilterExpression.SUB_ALL
                : new FilterExpression(tagExpression);

        try {
            this.simpleConsumer = ClientServiceProvider.loadService()
                    .newSimpleConsumerBuilder()
                    .setClientConfiguration(clientConfig)
                    .setConsumerGroup(consumerGroup)
                    .setSubscriptionExpressions(Collections.singletonMap(topic, filterExpression))
                    .setAwaitDuration(AWAIT_DURATION)
                    .build();
        } catch (ClientException e) {
            throw new MqConsumerInitException("创建 SimpleConsumer 失败", e);
        }
        log.info("[MqPuller] 初始化完成 topic={} group={} tag={} proxy={}",
                topic, consumerGroup, tagExpression, proxyEndpoint);
    }

    @Override
    public List<MessageView> receive(int batchSize, Duration invisibleDuration) {
        try {
            return simpleConsumer.receive(batchSize, invisibleDuration);
        } catch (ClientException e) {
            throw new MqConsumerInitException("拉取消息失败", e);
        }
    }

    @Override
    public void ack(MessageView message) {
        try {
            simpleConsumer.ack(message);
        } catch (ClientException e) {
            log.error("[MqPuller] 确认消息失败 msgId={}: {}", message.getMessageId(), e.getMessage());
        }
    }

    @Override
    public void close() {
        try {
            simpleConsumer.close();
            log.info("[MqPuller] 已关闭");
        } catch (IOException e) {
            log.warn("[MqPuller] 关闭失败: {}", e.getMessage());
        }
    }
}
