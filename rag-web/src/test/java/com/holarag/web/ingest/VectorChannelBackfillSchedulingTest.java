package com.holarag.web.ingest;

import com.holarag.core.vector.VectorIndexRebuilder;
import com.holarag.core.vector.VectorIndexRebuilders;

import com.holarag.web.lock.TaskLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 回填任务<b>被调度器真正触发</b>的测试。
 *
 * <p>为什么单独测这一层：任务逻辑正确 ≠ 定时器会调用它。
 * 既有的定时任务曾因互斥锁表缺失而<b>一次也没执行过</b>，
 * 而日志上只表现为「没有动静」——不专门测就会以为是「本来就没数据要补」。
 */
class VectorChannelBackfillSchedulingTest {

    @Test
    @DisplayName("任务被 @Scheduled 触发（按固定间隔重复执行）")
    void taskIsTriggeredByScheduler() {
        AtomicInteger runs = new AtomicInteger();

        new ApplicationContextRunner()
                .withUserConfiguration(SchedulingConfig.class)
                .withBean("task", VectorChannelBackfillTask.class,
                        () -> new VectorChannelBackfillTask(
                                new VectorIndexRebuilders(List.<VectorIndexRebuilder>of()),
                                new TaskLock() {
                                    @Override
                                    public boolean tryLock(String taskName) {
                                        runs.incrementAndGet();
                                        return true;
                                    }

                                    @Override
                                    public void unlock(String taskName) {
                                    }
                                }))
                .withPropertyValues("embedding.backfill-interval-ms=200")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    awaitRuns(runs, 1);
                });

        assertThat(runs.get()).isPositive();
    }

    private static void awaitRuns(AtomicInteger runs, int expected) {
        long deadline = System.currentTimeMillis() + 10_000L;
        while (System.currentTimeMillis() < deadline && runs.get() < expected) {
            try {
                Thread.sleep(50L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    @Configuration
    @EnableScheduling
    static class SchedulingConfig {
    }
}
