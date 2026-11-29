package com.holarag.web.lock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 定时任务互斥测试（TDD 红阶段）。
 *
 * <p>多实例部署下，多个实例会在同一时刻到达同一任务的触发点。必须保证同一时刻
 * 仅一个实例执行，否则对账与全量重建这类破坏性操作会并发进入，造成索引损坏。
 */
class TaskLockTest {

    @Test
    @DisplayName("并发获取锁时仅一个线程成功")
    void onlyOneThreadAcquiresLock() throws Exception {
        // Given 一个基于共享内存的锁实现与多个竞争者
        InMemoryTaskLock lock = new InMemoryTaskLock();
        int contenders = 8;
        CountDownLatch ready = new CountDownLatch(contenders);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger acquired = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(contenders);

        try {
            for (int i = 0; i < contenders; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    if (lock.tryLock("rebuild-task")) {
                        acquired.incrementAndGet();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        } finally {
            pool.shutdownNow();
        }

        // Then 只有一个线程拿到锁
        assertThat(acquired.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("释放锁后可被再次获取")
    void lockCanBeAcquiredAfterRelease() {
        InMemoryTaskLock lock = new InMemoryTaskLock();

        assertThat(lock.tryLock("rebuild-task")).isTrue();
        lock.unlock("rebuild-task");

        assertThat(lock.tryLock("rebuild-task")).isTrue();
    }

    @Test
    @DisplayName("不同任务名互不阻塞")
    void differentTaskNamesDoNotBlockEachOther() {
        InMemoryTaskLock lock = new InMemoryTaskLock();

        assertThat(lock.tryLock("task-a")).isTrue();
        assertThat(lock.tryLock("task-b")).isTrue();
    }

    /**
     * 基于共享内存的锁实现：用于在单测中复现「多实例共享同一锁存储」的语义。
     */
    static final class InMemoryTaskLock implements TaskLock {
        private final java.util.Set<String> held = java.util.concurrent.ConcurrentHashMap.newKeySet();

        @Override
        public boolean tryLock(String taskName) {
            return held.add(taskName);
        }

        @Override
        public void unlock(String taskName) {
            held.remove(taskName);
        }
    }
}
