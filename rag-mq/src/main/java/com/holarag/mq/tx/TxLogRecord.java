package com.holarag.mq.tx;

/**
 * 本地事务日志记录（对应 {@code tx_log} 表）。
 *
 * @param txId   事务 ID，同时写入消息 keys 供 Broker 回查时定位
 * @param status 事务结论：COMMITTED / ROLLBACK
 */
public record TxLogRecord(String txId, TxLogStatus status) {

    public static TxLogRecord committed(String txId) {
        return new TxLogRecord(txId, TxLogStatus.COMMITTED);
    }

    public static TxLogRecord rolledBack(String txId) {
        return new TxLogRecord(txId, TxLogStatus.ROLLBACK);
    }
}
