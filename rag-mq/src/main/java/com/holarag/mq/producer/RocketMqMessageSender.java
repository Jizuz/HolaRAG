package com.holarag.mq.producer;

import org.apache.rocketmq.client.apis.ClientConfiguration;
import org.apache.rocketmq.client.apis.ClientServiceProvider;
import org.apache.rocketmq.client.apis.producer.Producer;
import org.apache.rocketmq.client.apis.message.Message;

import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * RocketMQ 5.x 普通消息发送实现。
 */
public class RocketMqMessageSender implements MessageSender {

    private static final Logger log = LoggerFactory.getLogger(RocketMqMessageSender.class);

    private final Producer producer;

    public RocketMqMessageSender(String proxyEndpoint) {
        ClientConfiguration clientConfig = ClientConfiguration.newBuilder()
                .setEndpoints(proxyEndpoint)
                .build();
        try {
            this.producer = ClientServiceProvider.loadService()
                    .newProducerBuilder()
                    .setClientConfiguration(clientConfig)
                    .build();
        } catch (Exception e) {
            throw new MessageSendException("Producer 创建失败", e);
        }
    }

    @Override
    public void send(String topic, String tag, String body) {
        Message message = provider().newMessageBuilder()
                .setTopic(topic)
                .setTag(tag)
                .setBody(body.getBytes(StandardCharsets.UTF_8))
                .build();
        try {
            producer.send(message);
        } catch (Exception e) {
            log.error("[MessageSender] 消息发送失败 topic={} tag={}: {}", topic, tag, e.getMessage());
            throw new MessageSendException("消息发送失败: " + topic + "/" + tag, e);
        }
    }

    /**
     * 关闭 Producer。
     */
    public void close() {
        try {
            producer.close();
        } catch (Exception e) {
            log.warn("[MessageSender] Producer 关闭失败: {}", e.getMessage());
        }
    }

    private ClientServiceProvider provider() {
        return ClientServiceProvider.loadService();
    }
}
