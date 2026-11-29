package com.holarag.mq.idempotent;

import org.springframework.jdbc.core.JdbcTemplate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 {@code mq_idempotent} 表的消费幂等实现。
 *
 * <p>跨实例成立的关键在于：所有实例连接同一张表，而非各自的进程内存。
 * 表结构为 {@code (msg_id, consumer_group)} 联合主键，天然去重。
 */
public class JdbcIdempotencyStore implements IdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcIdempotencyStore.class);

    private final JdbcTemplate jdbcTemplate;
    private final String tableName;

    public JdbcIdempotencyStore(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, "mq_idempotent");
    }

    public JdbcIdempotencyStore(JdbcTemplate jdbcTemplate, String tableName) {
        this.jdbcTemplate = jdbcTemplate;
        this.tableName = tableName;
    }

    @Override
    public boolean isHandled(String msgId, String consumerGroup) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM " + tableName + " WHERE msg_id = ? AND consumer_group = ?",
                Integer.class, msgId, consumerGroup);
        return count != null && count > 0;
    }

    @Override
    public boolean markIfAbsent(String msgId, String consumerGroup) {
        try {
            int updated = jdbcTemplate.update(
                    "INSERT IGNORE INTO " + tableName + " (msg_id, consumer_group) VALUES (?, ?)",
                    msgId, consumerGroup);
            return updated > 0;
        } catch (RuntimeException e) {
            log.error("[Idempotent] 写入幂等记录失败 msgId={}，按未处理继续以触发重试: {}", msgId, e.getMessage());
            throw e;
        }
    }

    @Override
    public int cleanupExpired(long retentionMillis) {
        long cutoff = System.currentTimeMillis() - retentionMillis;
        return jdbcTemplate.update(
                "DELETE FROM " + tableName + " WHERE consumed_at < FROM_UNIXTIME(?)",
                cutoff / 1000);
    }
}
