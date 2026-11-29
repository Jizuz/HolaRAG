package com.holarag.mq.consumer;

import com.holarag.mq.consume.BaseMessageConsumer;
import com.holarag.mq.consume.StubMessageView;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 消费者生命周期测试（TDD 红阶段）。
 *
 * <p>验证三件事：启动后开始消费、关闭后停止并释放、单消费者初始化失败不影响其他消费者。
 */
class MqConsumerStarterTest {

    @Test
    @DisplayName("启动后消费者开始拉取消息")
    void startsAndPullsMessages() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        RecordingPuller puller = new RecordingPuller();
        puller.messages.add(StubMessageView.of("msg-1", 1));

        PullingMessageConsumer consumer = new PullingMessageConsumer(
                "ingest", puller, consumerTemplate(message -> received.countDown()), 10, Duration.ofSeconds(30));
        MqConsumerStarter starter = new MqConsumerStarter(List.of(consumer));

        starter.startAll();

        assertThat(received.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(consumer.isRunning()).isTrue();

        starter.stopAll();
    }

    @Test
    @DisplayName("关闭后消费者停止并释放拉取器")
    void stopsAndReleasesResources() {
        RecordingPuller puller = new RecordingPuller();
        PullingMessageConsumer consumer = new PullingMessageConsumer(
                "ingest", puller, consumerTemplate(message -> {
                }), 10, Duration.ofSeconds(30));
        MqConsumerStarter starter = new MqConsumerStarter(List.of(consumer));

        starter.startAll();
        starter.stopAll();

        assertThat(consumer.isRunning()).isFalse();
        assertThat(puller.closed).isTrue();
    }

    @Test
    @DisplayName("单个消费者初始化失败不影响其他消费者，也不抛出异常")
    void oneFailingConsumerDoesNotBreakOthers() {
        RecordingPuller okPuller = new RecordingPuller();
        PullingMessageConsumer ok = new PullingMessageConsumer(
                "ok", okPuller, consumerTemplate(message -> {
                }), 10, Duration.ofSeconds(30));
        PullingMessageConsumer broken = new PullingMessageConsumer(
                "broken", new FailingPuller(), consumerTemplate(message -> {
                }), 10, Duration.ofSeconds(30));

        MqConsumerStarter starter = new MqConsumerStarter(List.of(broken, ok));

        // 不抛异常即为通过
        assertThatCode(() -> starter.startAll()).doesNotThrowAnyException();
        assertThat(ok.isRunning()).isTrue();

        assertThatCode(() -> starter.stopAll()).doesNotThrowAnyException();
    }

    private BaseMessageConsumer consumerTemplate(java.util.function.Consumer<MessageView> handler) {
        return new BaseMessageConsumer("test-group", "test-topic", 3, null, null, message -> {
        }, handler);
    }

    /** 记录拉取与关闭动作的拉取器替身。 */
    static final class RecordingPuller implements MessagePuller {
        final List<MessageView> messages = new ArrayList<>();
        volatile boolean closed;

        @Override
        public List<MessageView> receive(int batchSize, Duration invisibleDuration) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            List<MessageView> batch = new ArrayList<>(messages);
            messages.clear();
            return batch;
        }

        @Override
        public void ack(MessageView message) {
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** 初始化即失败的拉取器替身。 */
    static final class FailingPuller implements MessagePuller {
        @Override
        public List<MessageView> receive(int batchSize, Duration invisibleDuration) {
            throw new MqConsumerInitException("模拟初始化失败", new RuntimeException("broker down"));
        }

        @Override
        public void ack(MessageView message) {
        }

        @Override
        public void close() {
        }
    }
}
