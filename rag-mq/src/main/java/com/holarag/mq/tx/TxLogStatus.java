package com.holarag.mq.tx;

/**
 * 本地事务结论。
 */
public enum TxLogStatus {
    /** 本地事务已提交。 */
    COMMITTED,
    /** 本地事务已回滚。 */
    ROLLBACK
}
