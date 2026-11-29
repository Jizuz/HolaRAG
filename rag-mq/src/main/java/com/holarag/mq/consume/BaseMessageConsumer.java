package com.holarag.mq.consume;

import com.holarag.mq.idempotent.IdempotencyStore;

import org.apache.rocketmq.client.apis.message.MessageView;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 拉模式消费基类：把「收到消息 → 判定 → 处理 → 确认/重投」的模板固化。
 *
 * <p><b>四种结局</b>（决定消息会不会丢、会不会重复处理）：
 * <ol>
 *   <li><b>处理成功</b> → 确认消息；</li>
 *   <li><b>处理失败且未达重试上限</b> → <b>不确认</b>，待不可见时长到期由 Broker 重投；</li>
 *   <li><b>处理失败且已达重试上限</b> → 确认并记入死信，避免无限重投；</li>
 *   <li><b>前置判定跳过</b>（幂等命中 / 版本过期）→ 确认消息，不执行业务处理。</li>
 * </ol>
 *
 * <p>幂等判定走 {@link IdempotencyStore}（数据库表）而非进程内存集合——
 * 多实例部署时进程内集合无法跨实例生效，会导致重复处理。
 */
public class BaseMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(BaseMessageConsumer.class);

    private final String consumerGroup;
    private final String topic;
    private final int maxRetryTimes;
    private final IdempotencyStore idempotencyStore;
    private final VersionGuard versionGuard;
    private final Consumer<MessageView> acker;
    private final Consumer<MessageView> handler;

    private final AtomicLong deadLetterCount = new AtomicLong();

    public BaseMessageConsumer(String consumerGroup,
                               String topic,
                               int maxRetryTimes,
                               IdempotencyStore idempotencyStore,
                               VersionGuard versionGuard,
                               Consumer<MessageView> acker,
                               Consumer<MessageView> handler) {
        this.consumerGroup = consumerGroup;
        this.topic = topic;
        this.maxRetryTimes = maxRetryTimes;
        this.idempotencyStore = idempotencyStore;
        this.versionGuard = versionGuard;
        this.acker = acker;
        this.handler = handler;
    }

    /**
     * 处理单条消息。
     *
     * @param message 消息视图
     */
    public void handleMessage(MessageView message) {
        String msgId = message.getMessageId().toString();
        int deliveryAttempt = message.getDeliveryAttempt();

        // 前置判定一：幂等命中 → 跳过并确认
        if (idempotencyStore != null && idempotencyStore.isHandled(msgId, consumerGroup)) {
            log.info("[Consume] 消息已处理过，跳过 msgId={}", msgId);
            confirm(message, msgId);
            return;
        }

        // 前置判定二：版本过期 → 跳过并确认，不回写索引
        if (versionGuard != null && versionGuard.isExpiredSafely(versionOf(message))) {
            log.info("[Consume] 事件版本过期，跳过 msgId={}", msgId);
            confirm(message, msgId);
            return;
        }

        try {
            handler.accept(message);
            if (idempotencyStore != null) {
                idempotencyStore.markIfAbsent(msgId, consumerGroup);
            }
            confirm(message, msgId);
        } catch (RuntimeException e) {
            int retryTimes = deliveryAttempt - 1;
            if (retryTimes >= maxRetryTimes) {
                // 重试超限：确认并记入死信，避免无限重投
                deadLetterCount.incrementAndGet();
                log.error("[Consume] 重试超限，转入死信 msgId={} deliveryAttempt={} maxRetry={}",
                        msgId, deliveryAttempt, maxRetryTimes, e);
                confirm(message, msgId);
            } else {
                // 不确认：待不可见时长到期后由 Broker 自动重投
                log.warn("[Consume] 处理失败，将重投 msgId={} deliveryAttempt={}: {}",
                        msgId, deliveryAttempt, e.getMessage());
            }
        }
    }

    /**
     * 确认消息。
     */
    protected void confirm(MessageView message, String msgId) {
        acker.accept(message);
        log.debug("[Consume] 已确认 msgId={}", msgId);
    }

    /**
     * 死信计数。
     */
    public long deadLetterCount() {
        return deadLetterCount.get();
    }

    public String consumerGroup() {
        return consumerGroup;
    }

    public String topic() {
        return topic;
    }

    /**
     * 从消息属性中取版本号；缺省视为 0（不做过期判定）。
     */
    protected long versionOf(MessageView message) {
        var properties = message.getProperties();
        if (properties == null) {
            return 0L;
        }
        String version = properties.get("version");
        if (version == null) {
            return 0L;
        }
        try {
            return Long.parseLong(version);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
