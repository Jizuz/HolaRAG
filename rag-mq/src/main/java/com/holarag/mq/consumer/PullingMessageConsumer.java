package com.holarag.mq.consumer;

import com.holarag.mq.consume.BaseMessageConsumer;

import org.apache.rocketmq.client.apis.message.MessageView;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 拉模式消费循环：单线程持续拉取，逐条交给 {@link BaseMessageConsumer} 处理。
 *
 * <p>单线程拉取是刻意的：消息的处理顺序在单个消费组内保持稳定，
 * 且避免多线程下「同一文档的并发更新」造成索引写入顺序颠倒。
 * 需要提高吞吐时按分片增加消费者实例，而不是在实例内加线程。
 */
public class PullingMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(PullingMessageConsumer.class);

    private final MessagePuller puller;
    private final BaseMessageConsumer consumer;
    private final int batchSize;
    private final Duration invisibleDuration;
    private final String name;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private ExecutorService executor;

    public PullingMessageConsumer(String name,
                                  MessagePuller puller,
                                  BaseMessageConsumer consumer,
                                  int batchSize,
                                  Duration invisibleDuration) {
        this.name = name;
        this.puller = puller;
        this.consumer = consumer;
        this.batchSize = batchSize;
        this.invisibleDuration = invisibleDuration;
    }

    /**
     * 启动消费循环。
     */
    public void start() {
        if (!running.compareAndSet(false, true)) {
            return;
        }
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "mq-consumer-" + name);
            t.setDaemon(true);
            return t;
        });
        executor.submit(this::pullLoop);
        log.info("[MqConsumer] 已启动 name={} topic={} group={}",
                name, consumer.topic(), consumer.consumerGroup());
    }

    /**
     * 停止消费循环并释放资源。
     */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        if (executor != null) {
            executor.shutdown();
            try {
                if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                    executor.shutdownNow();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                executor.shutdownNow();
            }
        }
        puller.close();
        log.info("[MqConsumer] 已停止 name={}", name);
    }

    /**
     * 拉取循环。
     */
    private void pullLoop() {
        while (running.get()) {
            try {
                List<MessageView> messages = puller.receive(batchSize, invisibleDuration);
                if (messages == null || messages.isEmpty()) {
                    continue;
                }
                for (MessageView message : messages) {
                    if (!running.get()) {
                        return;
                    }
                    consumer.handleMessage(message);
                }
            } catch (RuntimeException e) {
                if (!running.get()) {
                    return;
                }
                log.error("[MqConsumer] 拉取循环异常 name={}: {}", name, e.getMessage());
            }
        }
    }

    public boolean isRunning() {
        return running.get();
    }

    public String name() {
        return name;
    }
}
