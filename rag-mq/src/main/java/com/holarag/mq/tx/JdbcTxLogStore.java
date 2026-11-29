package com.holarag.mq.tx;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;

/**
 * 基于 MySQL 的事务日志存储。
 *
 * <p><b>必须读主库</b>：若读从库遇到复制延迟，刚提交的事务会被误判为「查不到」，
 * 进而被错误地回滚（README §2.5.1 回查约束）。
 */
public class JdbcTxLogStore implements TxLogStore {

    private final JdbcTemplate jdbcTemplate;

    public JdbcTxLogStore(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public Optional<TxLogRecord> findByTxId(String txId) {
        List<TxLogRecord> records = jdbcTemplate.query(
                "SELECT tx_id, status FROM tx_log WHERE tx_id = ?",
                (rs, rowNum) -> new TxLogRecord(rs.getString("tx_id"),
                        TxLogStatus.valueOf(rs.getString("status"))),
                txId);
        return records.stream().findFirst();
    }
}
