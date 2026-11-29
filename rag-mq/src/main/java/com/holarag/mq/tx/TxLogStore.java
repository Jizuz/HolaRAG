package com.holarag.mq.tx;

import java.util.Optional;

/**
 * 本地事务日志存储。
 *
 * <p>生产实现读 {@code tx_log} 表。实现方<b>必须读主库</b>——若读从库遇到复制延迟，
 * 刚提交的事务会被误判为「查不到」，进而被错误地回滚。
 */
public interface TxLogStore {

    /**
     * 按事务 ID 查询事务结论。
     *
     * @param txId 事务 ID
     * @return 记录；不存在表示本地事务未提交或尚未落库
 */
    Optional<TxLogRecord> findByTxId(String txId);
}
