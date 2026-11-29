package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.message.MessageId;
import org.apache.rocketmq.client.apis.message.MessageView;

import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MessageView 测试替身：仅实现回查所需的最小面。
 */
public class FakeMessageView implements MessageView {

    private final List<String> keys;

    private FakeMessageView(List<String> keys) {
        this.keys = keys;
    }

    /** 构造携带事务标识的消息。 */
    public static FakeMessageView withKey(String txId) {
        return new FakeMessageView(txId == null ? List.of() : List.of(txId));
    }

    @Override
    public MessageId getMessageId() {
        return null;
    }

    @Override
    public String getTopic() {
        return "test_topic";
    }

    @Override
    public ByteBuffer getBody() {
        return ByteBuffer.allocate(0);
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
        return keys;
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
        return 1;
    }
}
