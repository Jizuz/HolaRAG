package com.holarag.mq.consume;

import org.apache.rocketmq.client.apis.message.MessageId;
import org.apache.rocketmq.client.apis.message.MessageView;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MessageId 测试替身。
 */
record StubMessageId(String value) implements MessageId {

    @Override
    public String getVersion() {
        return "0";
    }

    @Override
    public String toString() {
        return value;
    }
}

/**
 * MessageView 测试替身：可指定消息 ID 与投递次数。
 */
public class StubMessageView implements MessageView {

    private final String msgId;
    private final int deliveryAttempt;

    public static StubMessageView of(String msgId, int deliveryAttempt) {
        return new StubMessageView(msgId, deliveryAttempt);
    }

    public StubMessageView(String msgId, int deliveryAttempt) {
        this.msgId = msgId;
        this.deliveryAttempt = deliveryAttempt;
    }

    @Override
    public MessageId getMessageId() {
        return new StubMessageId(msgId);
    }

    @Override
    public String getTopic() {
        return "test-topic";
    }

    @Override
    public ByteBuffer getBody() {
        return ByteBuffer.wrap("{}".getBytes());
    }

    @Override
    public Map<String, String> getProperties() {
        return Map.of();
    }

    @Override
    public Optional<String> getTag() {
        return Optional.empty();
    }

    @Override
    public Collection<String> getKeys() {
        return List.of(msgId);
    }

    @Override
    public Optional<String> getMessageGroup() {
        return Optional.empty();
    }

    @Override
    public Optional<String> getLiteTopic() {
        return Optional.empty();
    }

    @Override
    public Optional<Long> getDeliveryTimestamp() {
        return Optional.empty();
    }

    @Override
    public Optional<Integer> getPriority() {
        return Optional.empty();
    }

    @Override
    public String getBornHost() {
        return "127.0.0.1";
    }

    @Override
    public long getBornTimestamp() {
        return 0L;
    }

    @Override
    public int getDeliveryAttempt() {
        return deliveryAttempt;
    }
}
