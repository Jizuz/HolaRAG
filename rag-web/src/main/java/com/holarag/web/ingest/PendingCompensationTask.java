package com.holarag.web.ingest;

import com.holarag.web.lock.TaskLock;

import org.springframework.scheduling.annotation.Scheduled;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PENDING 补偿扫描的定时触发器（§2.5.1 第三道兜底）。
 *
 * <p><b>多实例互斥</b>：多实例部署时各实例都会到达同一触发点，
 * 必须靠<b>共享存储</b>的锁保证同一时刻只有一个实例执行——
 * 进程内锁在多实例下无效（README §7.7.2）。
 */
public class PendingCompensationTask {

    private static final Logger log = LoggerFactory.getLogger(PendingCompensationTask.class);

    /** 任务锁名。 */
    static final String LOCK_NAME = "pending-compensation";

    private final PendingCompensationScan scanner;
    private final TaskLock taskLock;

    public PendingCompensationTask(PendingCompensationScan scanner, TaskLock taskLock) {
        this.scanner = scanner;
        this.taskLock = taskLock;
    }

    /**
     * 扫描并重新投递滞留的待处理文档。
     */
    @Scheduled(fixedDelayString = "${rag.ingest.pending-scan-interval-ms:300000}")
    public void run() {
        if (!taskLock.tryLock(LOCK_NAME)) {
            log.debug("[CompensationTask] 未获取任务锁，本次跳过（其他实例正在执行）");
            return;
        }
        try {
            scanner.scan();
        } catch (RuntimeException e) {
            log.error("[CompensationTask] 补偿扫描异常", e);
        } finally {
            taskLock.unlock(LOCK_NAME);
        }
    }
}
