package com.holarag.web.ingest;

import com.holarag.web.lock.TaskLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 补偿扫描定时任务的互斥测试（TDD 红阶段，任务 2.1）。
 *
 * <p>进程内锁在多实例下无效——必须用共享存储的锁，否则多个实例会同时重新投递同一批文档。
 */
class PendingCompensationTaskTest {

    @Test
    @DisplayName("未获取任务锁时跳过，不执行扫描")
    void skipsWhenLockNotAcquired() {
        RecordingScanner scanner = new RecordingScanner();
        StubTaskLock lock = new StubTaskLock(false);

        new PendingCompensationTask(scanner, lock).run();

        assertThat(scanner.calls.get()).isFalse();
        assertThat(lock.released.get()).isFalse();
    }

    @Test
    @DisplayName("获取到锁时执行扫描，并在结束后释放锁")
    void runsAndReleasesLock() {
        RecordingScanner scanner = new RecordingScanner();
        StubTaskLock lock = new StubTaskLock(true);

        new PendingCompensationTask(scanner, lock).run();

        assertThat(scanner.calls.get()).isTrue();
        assertThat(lock.released.get()).isTrue();
    }

    @Test
    @DisplayName("扫描异常时仍然释放锁——否则锁会一直被占住")
    void releasesLockEvenWhenScanFails() {
        RecordingScanner scanner = new RecordingScanner();
        scanner.failWith = new IllegalStateException("模拟扫描异常");
        StubTaskLock lock = new StubTaskLock(true);

        new PendingCompensationTask(scanner, lock).run();

        assertThat(lock.released.get()).isTrue();
    }

    /**
     * 扫描器替身。
     */
    static final class RecordingScanner implements PendingCompensationScan {

        final AtomicBoolean calls = new AtomicBoolean();
        RuntimeException failWith;

        @Override
        public CompensationReport scan() {
            calls.set(true);
            if (failWith != null) {
                throw failWith;
            }
            return new CompensationReport(0, 0, 0, java.util.List.of());
        }
    }

    /**
     * 任务锁替身。
     */
    static final class StubTaskLock implements TaskLock {

        private final boolean acquired;
        final AtomicBoolean released = new AtomicBoolean();

        StubTaskLock(boolean acquired) {
            this.acquired = acquired;
        }

        @Override
        public boolean tryLock(String taskName) {
            return acquired;
        }

        @Override
        public void unlock(String taskName) {
            released.set(true);
        }
    }
}
