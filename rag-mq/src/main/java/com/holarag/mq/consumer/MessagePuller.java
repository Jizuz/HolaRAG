package com.holarag.mq.consumer;

import org.apache.rocketmq.client.apis.message.MessageView;

import java.time.Duration;
import java.util.List;

/**
 * 消息拉取器（SimpleConsumer 抽出的缝）。
 *
 * <p>抽出这一层是为了让消费循环的调度逻辑能在单元测试中验证，
 * 而不连接真实 Broker。生产实现为 {@link RocketMqMessagePuller}。
 */
public interface MessagePuller extends AutoCloseable {

    /**
     * 批量拉取消息。
     *
     * @param batchSize         批量条数
     * @param invisibleDuration 消息不可见时长：拉到后多少秒内不 ack，Broker 自动重试
     * @return 拉到的消息；无消息时返回空列表
     */
    List<MessageView> receive(int batchSize, Duration invisibleDuration);

    /**
     * 确认消息。
     */
    void ack(MessageView message);

    @Override
    void close();
}
