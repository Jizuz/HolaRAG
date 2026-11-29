package com.holarag.mq.consume;

import com.holarag.mq.idempotent.IdempotencyStore;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 拉模式消费基类行为测试（TDD 红阶段）。
 *
 * <p>覆盖四种消息结局：成功确认、失败重投、重试超限进死信、跳过（幂等或过期）。
 * 这些行为决定「消息会不会丢」与「会不会重复处理」，是消费端最关键的部分。
 */
class BaseMessageConsumerTest {

    @Test
    @DisplayName("处理成功后确认消息")
    void acksOnSuccess() {
        RecordingPuller puller = new RecordingPuller();
        puller.messages.add(message("msg-1", 1));

        BaseMessageConsumer consumer = consumer(puller, msg -> {
            // 处理成功
        });

        consumer.handleMessage(puller.messages.get(0));

        assertThat(puller.acked).containsExactly("msg-1");
    }

    @Test
    @DisplayName("处理失败不确认，等待 Broker 重投")
    void doesNotAckOnFailure() {
        RecordingPuller puller = new RecordingPuller();
        puller.messages.add(message("msg-1", 1));

        BaseMessageConsumer consumer = consumer(puller, msg -> {
            throw new IllegalStateException("boom");
        });

        consumer.handleMessage(puller.messages.get(0));

        // 不确认 → 不可见时长到期后由 Broker 自动重投
        assertThat(puller.acked).isEmpty();
    }

    @Test
    @DisplayName("重试次数超限后确认消息并记入死信")
    void deadLettersAfterMaxRetries() {
        RecordingPuller puller = new RecordingPuller();
        // 第 4 次投递：已重试 3 次（maxRetry=3），超限
        puller.messages.add(message("msg-1", 4));

        BaseMessageConsumer consumer = consumer(puller, msg -> {
            throw new IllegalStateException("boom");
        });

        consumer.handleMessage(puller.messages.get(0));

        assertThat(puller.acked).containsExactly("msg-1");
        assertThat(consumer.deadLetterCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("重试次数未超限时仅重投，不确认也不进死信")
    void retriesWithoutDeadLetteringBeforeLimit() {
        RecordingPuller puller = new RecordingPuller();
        // 第 3 次投递：仅重试 2 次，未达上限
        puller.messages.add(message("msg-1", 3));

        BaseMessageConsumer consumer = consumer(puller, msg -> {
            throw new IllegalStateException("boom");
        });

        consumer.handleMessage(puller.messages.get(0));

        assertThat(puller.acked).isEmpty();
        assertThat(consumer.deadLetterCount()).isZero();
    }

    @Test
    @DisplayName("幂等命中的消息被跳过并确认，不执行业务处理")
    void skipsAlreadyHandledMessage() {
        RecordingPuller puller = new RecordingPuller();
        puller.messages.add(message("msg-1", 1));
        AtomicInteger businessCalls = new AtomicInteger();

        BaseMessageConsumer consumer = new BaseMessageConsumer(
                "test-group", "test-topic", 3,
                new AlwaysHandledIdempotencyStore(),
                null,
                puller::ack,
                msg -> businessCalls.incrementAndGet());

        consumer.handleMessage(puller.messages.get(0));

        assertThat(businessCalls.get()).isZero();
        assertThat(puller.acked).containsExactly("msg-1");
    }

    @Test
    @DisplayName("版本过期的事件被跳过并确认，不回写索引")
    void skipsStaleVersionEvent() {
        RecordingPuller puller = new RecordingPuller();
        puller.messages.add(message("msg-1", 1));
        AtomicInteger businessCalls = new AtomicInteger();

        // 权威源当前版本为 5，事件版本为 1 → 过期
        BaseMessageConsumer consumer = new BaseMessageConsumer(
                "test-group", "test-topic", 3,
                new NeverHandledIdempotencyStore(),
                new VersionGuard(() -> 5L),
                puller::ack,
                msg -> businessCalls.incrementAndGet());

        consumer.handleMessage(puller.messages.get(0));

        assertThat(businessCalls.get()).isZero();
        assertThat(puller.acked).containsExactly("msg-1");
    }

    private BaseMessageConsumer consumer(RecordingPuller puller,
                                         java.util.function.Consumer<org.apache.rocketmq.client.apis.message.MessageView> handler) {
        return new BaseMessageConsumer(
                "test-group", "test-topic", 3,
                new NeverHandledIdempotencyStore(),
                null,
                puller::ack,
                handler);
    }

    private static MessageView message(String msgId, int deliveryAttempt) {
        return new StubMessageView(msgId, deliveryAttempt);
    }

    /** 记录确认动作的拉取器替身。 */
    static final class RecordingPuller {
        final List<MessageView> messages = new ArrayList<>();
        final List<String> acked = new ArrayList<>();

        void ack(MessageView message) {
            acked.add(message.getMessageId().toString());
        }
    }

    /** 幂等存储：全部视为已处理。 */
    static final class AlwaysHandledIdempotencyStore implements IdempotencyStore {
        @Override
        public boolean isHandled(String msgId, String consumerGroup) {
            return true;
        }

        @Override
        public boolean markIfAbsent(String msgId, String consumerGroup) {
            return false;
        }

        @Override
        public int cleanupExpired(long retentionMillis) {
            return 0;
        }
    }

    /** 幂等存储：全部视为未处理。 */
    static final class NeverHandledIdempotencyStore implements IdempotencyStore {
        @Override
        public boolean isHandled(String msgId, String consumerGroup) {
            return false;
        }

        @Override
        public boolean markIfAbsent(String msgId, String consumerGroup) {
            return true;
        }

        @Override
        public int cleanupExpired(long retentionMillis) {
            return 0;
        }
    }
}
