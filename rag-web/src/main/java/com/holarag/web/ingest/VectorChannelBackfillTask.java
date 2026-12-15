package com.holarag.web.ingest;

import com.holarag.core.vector.VectorIndexRebuilder;
import com.holarag.core.vector.VectorIndexRebuilders;

import com.holarag.web.lock.TaskLock;

import org.springframework.scheduling.annotation.Scheduled;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 通道级向量索引的定时回填。
 *
 * <p><b>为什么必须有它</b>：备用通道的 collection 是<b>派生索引</b>——
 * 它不会自己长出来。主通道在时靠入库双写把它填满，主通道故障期间则无人写它；
 * 若此时才第一次启用备用通道，它的 collection 是空的，
 * 故障转移会切到一个空索引——<b>返回 0 条，比不做容灾更糟</b>。
 *
 * <p>本任务按「缺口」回填：找出权威源里生效、但某通道没有写入状态的分片，
 * 补上向量。缺口表让这个判断不必扫全量索引。
 *
 * <p><b>多实例互斥</b>：与补偿扫描同理，靠共享存储的锁保证同一时刻只有一个实例执行。
 */
public class VectorChannelBackfillTask {

    private static final Logger log = LoggerFactory.getLogger(VectorChannelBackfillTask.class);

    /** 任务锁名。 */
    static final String LOCK_NAME = "vector-channel-backfill";

    /** 单次回填的分片数上限。 */
    public static final int DEFAULT_BATCH_LIMIT = 200;

    private final VectorIndexRebuilders rebuilders;
    private final TaskLock taskLock;
    private final int batchLimit;

    public VectorChannelBackfillTask(VectorIndexRebuilders rebuilders, TaskLock taskLock) {
        this(rebuilders, taskLock, DEFAULT_BATCH_LIMIT);
    }

    public VectorChannelBackfillTask(VectorIndexRebuilders rebuilders, TaskLock taskLock, int batchLimit) {
        this.rebuilders = rebuilders;
        this.taskLock = taskLock;
        this.batchLimit = batchLimit <= 0 ? DEFAULT_BATCH_LIMIT : batchLimit;
    }

    /**
     * 回填各通道缺失的分片。
     */
    @Scheduled(fixedDelayString = "${embedding.backfill-interval-ms:600000}")
    public void run() {
        if (!taskLock.tryLock(LOCK_NAME)) {
            log.debug("[BackfillTask] 未获取任务锁，本次跳过（其他实例正在执行）");
            return;
        }
        try {
            log.info("[BackfillTask] 开始通道向量回填 channels={}", rebuilders.channelIds());
            for (VectorIndexRebuilder rebuilder : rebuilders.all()) {
                try {
                    int written = rebuilder.backfillMissing(batchLimit);
                    if (written > 0) {
                        log.info("[BackfillTask] 通道向量回填 channel={} written={}",
                                rebuilder.channelId(), written);
                    }
                } catch (RuntimeException e) {
                    // 单个通道失败不影响其它通道：备用通道不可用不该拖垮主通道的回填
                    log.warn("[BackfillTask] 通道回填失败 channel={} reason={}",
                            rebuilder.channelId(), e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.error("[BackfillTask] 回填任务异常", e);
        } finally {
            taskLock.unlock(LOCK_NAME);
        }
    }
}
