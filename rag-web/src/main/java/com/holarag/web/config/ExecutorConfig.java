package com.holarag.web.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 线程池装配：在线检索与离线入库<b>物理隔离</b>。
 *
 * <p>README §7.2 第 3 项：
 * <ul>
 *   <li>{@code retrieveExecutor}：核心 32 / 最大 64 / 有界队列 200；
 *       拒绝时由调用方返回降级结果；</li>
 *   <li>{@code ingestExecutor}：核心 4 / 队列 1000；
 *       拒绝时抛回调用方，由消息重回 MQ 延迟重投。</li>
 * </ul>
 *
 * <p>两者都是独立的 {@link ThreadPoolExecutor}，<b>禁止共用 CommonPool</b>——
 * 共用即等价于没有隔离。
 */
@Configuration
@EnableConfigurationProperties(ExecutorProperties.class)
public class ExecutorConfig {

    private static final Logger log = LoggerFactory.getLogger(ExecutorConfig.class);

    /**
     * 在线检索线程池。
     */
    @Bean("retrieveExecutor")
    public ThreadPoolTaskExecutor retrieveExecutor(ExecutorProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getRetrieveCoreSize());
        executor.setMaxPoolSize(properties.getRetrieveMaxSize());
        executor.setQueueCapacity(properties.getRetrieveQueueCapacity());
        executor.setThreadNamePrefix("retrieve-");
        // 拒绝时抛异常，由检索层捕获后返回降级结果（mode=degraded）
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(20);
        log.info("[ExecutorConfig] retrieveExecutor core={} max={} queue={}",
                properties.getRetrieveCoreSize(), properties.getRetrieveMaxSize(),
                properties.getRetrieveQueueCapacity());
        return executor;
    }

    /**
     * 入库线程池：解析与切分在此执行。
     */
    @Bean("ingestExecutor")
    public ThreadPoolTaskExecutor ingestExecutor(ExecutorProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getIngestCoreSize());
        executor.setMaxPoolSize(properties.getIngestMaxSize());
        executor.setQueueCapacity(properties.getIngestQueueCapacity());
        executor.setThreadNamePrefix("ingest-");
        // 拒绝时抛异常：调用方据此让消息重回 MQ 延迟重投，而不是丢任务
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.AbortPolicy());
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        log.info("[ExecutorConfig] ingestExecutor core={} max={} queue={}",
                properties.getIngestCoreSize(), properties.getIngestMaxSize(),
                properties.getIngestQueueCapacity());
        return executor;
    }
}
