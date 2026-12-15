package com.holarag.web.lock;

import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MySQL 的定时任务互斥锁。
 *
 * <p>借助唯一键实现「抢占」语义：插入成功即获得锁，插入冲突即表示其他实例已持锁。
 * 锁记录带过期时间，持锁实例宕机后锁可被自动接管，避免永久阻塞。
 *
 * <p><b>注意</b>：锁的过期时间必须大于任务最长执行时间，否则任务尚未完成锁已过期，
 * 另一实例会并发进入。
 */
public class JdbcTaskLock implements TaskLock {

    private static final Logger log = LoggerFactory.getLogger(JdbcTaskLock.class);

    private final JdbcTemplate jdbcTemplate;
    private final String tableName;
    private final Duration lockTimeout;

    public JdbcTaskLock(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, "shedlock", Duration.ofMinutes(30));
    }

    public JdbcTaskLock(JdbcTemplate jdbcTemplate, String tableName, Duration lockTimeout) {
        this.jdbcTemplate = jdbcTemplate;
        this.tableName = tableName;
        this.lockTimeout = lockTimeout;
    }

    @Override
    public boolean tryLock(String taskName) {
        // 截断到毫秒：TIMESTAMP(3) 存的是毫秒精度，写入前先对齐，
        // 否则「写进去的值」与「读回来比较的值」可能差 1 毫秒（MySQL 对超出精度的部分会四舍五入），
        // 表现为「明明抢到了锁却判定没拿到」，任务永远不执行。
        Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        Instant expiresAt = now.plus(lockTimeout).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        try {
            jdbcTemplate.update(
                    "INSERT INTO " + tableName + " (name, locked_until, locked_at) VALUES (?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE locked_until = IF(locked_until < ?, ?, locked_until), "
                            + "locked_at = IF(locked_until < ?, ?, locked_at)",
                    taskName, java.sql.Timestamp.from(expiresAt), java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(expiresAt), java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now));
            // 判定归属：读回 locked_until，与本次写入的到期时间一致才说明锁是「本次拿到」的。
            //
            // 不能用 affected rows 判定：MySQL Connector/J 默认返回「命中行数」，
            // 未发生变化的 UPDATE 也返回 1——会把「别人已持锁」误判成「本次拿到」，
            // 于是相隔不到 1 秒的两个实例会同时进入任务（破坏性操作并发执行）。
            boolean acquired = isHeldByCurrentAttempt(taskName, expiresAt);
            if (!acquired) {
                log.debug("[TaskLock] 任务 {} 已被其他实例持锁，本次跳过", taskName);
            }
            return acquired;
        } catch (RuntimeException e) {
            log.error("[TaskLock] 获取锁失败 task={}，本次跳过以免并发执行: {}", taskName, e.getMessage());
            return false;
        }
    }

    @Override
    public void unlock(String taskName) {
        try {
            jdbcTemplate.update("DELETE FROM " + tableName + " WHERE name = ?", taskName);
        } catch (RuntimeException e) {
            log.warn("[TaskLock] 释放锁失败 task={}，将由过期机制兜底: {}", taskName, e.getMessage());
        }
    }

    /**
     * 判断锁当前是否由本次尝试持有。
     *
     * <p>判据是 {@code locked_until} 与本次写入的到期时间<b>完全一致</b>：
     * <ul>
     *   <li>本次插入 / 本次把已过期的锁刷新 → {@code locked_until} 就是本次写的值 → 持有；</li>
     *   <li>别人正持锁 → {@code locked_until} 是对方的值 → 不持有。</li>
     * </ul>
     *
     * <p><b>为什么不用「时间差小于 1 秒」</b>：那个判据无法区分
     * 「同一毫秒内的另一个实例」——两者都像是「刚写入」，结果两个实例一起执行破坏性任务。
     */
    private boolean isHeldByCurrentAttempt(String taskName, Instant expiresAt) {
        java.sql.Timestamp lockedUntil = jdbcTemplate.queryForObject(
                "SELECT locked_until FROM " + tableName + " WHERE name = ?",
                java.sql.Timestamp.class, taskName);
        if (lockedUntil == null) {
            return false;
        }
        return lockedUntil.getTime() == expiresAt.toEpochMilli();
    }
}
