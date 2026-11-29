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
        Instant now = Instant.now();
        Instant expiresAt = now.plus(lockTimeout);
        try {
            int updated = jdbcTemplate.update(
                    "INSERT INTO " + tableName + " (name, locked_until, locked_at) VALUES (?, ?, ?) "
                            + "ON DUPLICATE KEY UPDATE locked_until = IF(locked_until < ?, ?, locked_until), "
                            + "locked_at = IF(locked_until < ?, ?, locked_at)",
                    taskName, java.sql.Timestamp.from(expiresAt), java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(expiresAt), java.sql.Timestamp.from(now),
                    java.sql.Timestamp.from(now));
            // 仅当锁由「已过期」变为「本次持有」时，locked_at 才会被刷新为本次时间
            boolean acquired = updated > 0 && isHeldByCurrentAttempt(taskName, now);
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
     * 判断锁的持有时间是否为本次尝试写入的时间。
     *
     * <p>用于区分「抢占成功」与「命中已存在的有效锁」——后者不应被误判为获取成功。
     */
    private boolean isHeldByCurrentAttempt(String taskName, Instant attemptAt) {
        java.sql.Timestamp lockedAt = jdbcTemplate.queryForObject(
                "SELECT locked_at FROM " + tableName + " WHERE name = ?", java.sql.Timestamp.class, taskName);
        if (lockedAt == null) {
            return false;
        }
        return Math.abs(lockedAt.getTime() - attemptAt.toEpochMilli()) < 1000L;
    }
}
