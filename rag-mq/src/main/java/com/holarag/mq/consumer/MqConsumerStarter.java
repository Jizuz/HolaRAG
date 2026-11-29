package com.holarag.mq.consumer;

import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 消费者生命周期启动器。
 *
 * <p><b>关键约定</b>：单个消费者初始化失败（如 MQ 不可达）**不得导致应用启动失败**。
 * 失败只记录日志并跳过该消费者——MQ 暂时不可用不应让整个应用起不来；
 * 消费能力恢复后可由运维重启或由健康检查触发重建。
 */
@Component
public class MqConsumerStarter {

    private static final Logger log = LoggerFactory.getLogger(MqConsumerStarter.class);

    private final List<PullingMessageConsumer> consumers;

    public MqConsumerStarter(List<PullingMessageConsumer> consumers) {
        this.consumers = consumers;
    }

    /**
     * 上下文就绪后启动全部消费者。
     */
    @EventListener(ContextRefreshedEvent.class)
    public void startAll() {
        for (PullingMessageConsumer consumer : consumers) {
            try {
                consumer.start();
            } catch (RuntimeException e) {
                // 初始化失败只跳过该消费者，不影响应用启动
                log.error("[MqStarter] 消费者初始化失败，已跳过 name={}: {}", consumer.name(), e.getMessage());
            }
        }
        log.info("[MqStarter] 消费者启动完成，共 {} 个", consumers.size());
    }

    /**
     * 上下文关闭时释放全部消费者。
     */
    @EventListener(ContextClosedEvent.class)
    public void stopAll() {
        for (PullingMessageConsumer consumer : consumers) {
            try {
                consumer.stop();
            } catch (RuntimeException e) {
                log.warn("[MqStarter] 消费者释放失败 name={}: {}", consumer.name(), e.getMessage());
            }
        }
        log.info("[MqStarter] 消费者已全部释放");
    }
}
