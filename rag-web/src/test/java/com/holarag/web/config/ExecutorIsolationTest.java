package com.holarag.web.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 线程池物理隔离测试（TDD 红阶段，任务 5.3）。
 *
 * <p><b>为什么必须隔离</b>：文档解析是重 CPU / 重内存操作（PDFBox 逐页解析、
 * Excel 展开）。若与在线检索共用线程池，一个大文档的解析就能把检索线程占满，
 * 直接表现为 {@code /retrieve} 的 P99 延迟劣化——在线接口被离线任务拖垮。
 *
 * <p>README §7.2 第 3 项定稿：{@code retrieveExecutor}（核心 32 / 最大 64 /
 * 有界队列 200）与 {@code ingestExecutor}（核心 4 / 队列 1000）分开，
 * 禁止共用 CommonPool。
 */
class ExecutorIsolationTest {

    private final ExecutorProperties properties = new ExecutorProperties();

    @Test
    @DisplayName("两个线程池是彼此独立的实例，不共用线程")
    void executorsAreDistinctInstances() {
        ExecutorConfig config = new ExecutorConfig();

        ThreadPoolTaskExecutor retrieve = config.retrieveExecutor(properties);
        ThreadPoolTaskExecutor ingest = config.ingestExecutor(properties);
        retrieve.initialize();
        ingest.initialize();

        assertThat(retrieve).isNotSameAs(ingest);
        assertThat(retrieve.getThreadPoolExecutor()).isNotSameAs(ingest.getThreadPoolExecutor());
        retrieve.shutdown();
        ingest.shutdown();
    }

    @Test
    @DisplayName("线程池参数符合 README §7.2 定稿")
    void poolSizesFollowTheSpec() {
        ExecutorConfig config = new ExecutorConfig();

        ThreadPoolTaskExecutor retrieve = config.retrieveExecutor(properties);
        ThreadPoolTaskExecutor ingest = config.ingestExecutor(properties);
        retrieve.initialize();
        ingest.initialize();

        assertThat(retrieve.getCorePoolSize()).isEqualTo(32);
        assertThat(retrieve.getMaxPoolSize()).isEqualTo(64);
        // 队列容量看 remainingCapacity（元素数恒为 0，不是容量）
        assertThat(retrieve.getThreadPoolExecutor().getQueue().remainingCapacity()).isEqualTo(200);

        assertThat(ingest.getCorePoolSize()).isEqualTo(4);
        assertThat(ingest.getThreadPoolExecutor().getQueue().remainingCapacity()).isEqualTo(1000);

        retrieve.shutdown();
        ingest.shutdown();
    }

    @Test
    @DisplayName("解析占满 ingestExecutor 时，retrieveExecutor 仍能立即响应")
    void ingestSaturationDoesNotStarveRetrieval() throws Exception {
        ExecutorConfig config = new ExecutorConfig();
        ThreadPoolTaskExecutor retrieve = config.retrieveExecutor(properties);
        ThreadPoolTaskExecutor ingest = config.ingestExecutor(properties);
        retrieve.initialize();
        ingest.initialize();
        try {
            // 模拟大文件解析：占满 ingest 的全部核心线程并阻塞
            int core = ingest.getCorePoolSize();
            CountDownLatch occupied = new CountDownLatch(core);
            CountDownLatch release = new CountDownLatch(1);
            for (int i = 0; i < core; i++) {
                ingest.submit(() -> {
                    occupied.countDown();
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return null;
                });
            }
            assertThat(occupied.await(5, TimeUnit.SECONDS)).isTrue();

            // 检索链路必须仍能立即执行——这正是「物理隔离」的可观测含义
            CompletableFuture<String> probe =
                    CompletableFuture.supplyAsync(() -> "alive", retrieve);

            assertThat(probe.get(2, TimeUnit.SECONDS)).isEqualTo("alive");
            release.countDown();
        } finally {
            retrieve.shutdown();
            ingest.shutdown();
        }
    }
}
