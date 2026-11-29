package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.producer.TransactionResolution;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 事务回查测试（TDD 红阶段）。
 *
 * <p>回查结论必须来自持久化状态，且「查不到记录」时返回 UNKNOWN 而非 ROLLBACK——
 * 若武断回滚，会把「本地事务仍在进行中」的合法消息丢弃，造成数据丢失。
 */
class TxLogTransactionCheckerTest {

    @Test
    @DisplayName("查到已提交记录时返回 COMMIT")
    void committedRecordResolvesToCommit() {
        TxLogStore store = new InMemoryTxLogStore(Optional.of(TxLogRecord.committed("tx-1")));
        TxLogTransactionChecker checker = new TxLogTransactionChecker(store);

        TransactionResolution resolution = checker.check(messageWithKey("tx-1"));

        assertThat(resolution).isEqualTo(TransactionResolution.COMMIT);
    }

    @Test
    @DisplayName("查到已回滚记录时返回 ROLLBACK")
    void rolledBackRecordResolvesToRollback() {
        TxLogStore store = new InMemoryTxLogStore(Optional.of(TxLogRecord.rolledBack("tx-1")));
        TxLogTransactionChecker checker = new TxLogTransactionChecker(store);

        TransactionResolution resolution = checker.check(messageWithKey("tx-1"));

        assertThat(resolution).isEqualTo(TransactionResolution.ROLLBACK);
    }

    @Test
    @DisplayName("查不到记录时返回 UNKNOWN，绝不返回 ROLLBACK")
    void missingRecordResolvesToUnknownNotRollback() {
        TxLogStore store = new InMemoryTxLogStore(Optional.empty());
        TxLogTransactionChecker checker = new TxLogTransactionChecker(store);

        TransactionResolution resolution = checker.check(messageWithKey("tx-missing"));

        assertThat(resolution).isEqualTo(TransactionResolution.UNKNOWN);
    }

    @Test
    @DisplayName("消息缺少事务标识时返回 UNKNOWN，不做武断判定")
    void missingTxIdResolvesToUnknown() {
        TxLogStore store = new InMemoryTxLogStore(Optional.empty());
        TxLogTransactionChecker checker = new TxLogTransactionChecker(store);

        TransactionResolution resolution = checker.check(messageWithKey(null));

        assertThat(resolution).isEqualTo(TransactionResolution.UNKNOWN);
    }

    @Test
    @DisplayName("存储层异常时返回 UNKNOWN，不因查询失败而回滚消息")
    void storeFailureResolvesToUnknown() {
        TxLogStore store = new TxLogStore() {
            @Override
            public Optional<TxLogRecord> findByTxId(String txId) {
                throw new IllegalStateException("db unavailable");
            }
        };
        TxLogTransactionChecker checker = new TxLogTransactionChecker(store);

        TransactionResolution resolution = checker.check(messageWithKey("tx-1"));

        assertThat(resolution).isEqualTo(TransactionResolution.UNKNOWN);
    }

    /** 构造仅携带事务标识的消息替身。 */
    private static org.apache.rocketmq.client.apis.message.MessageView messageWithKey(String txId) {
        return FakeMessageView.withKey(txId);
    }

    /** 内存事务日志存储替身。 */
    private static final class InMemoryTxLogStore implements TxLogStore {
        private final Optional<TxLogRecord> record;

        private InMemoryTxLogStore(Optional<TxLogRecord> record) {
            this.record = record;
        }

        @Override
        public Optional<TxLogRecord> findByTxId(String txId) {
            return record;
        }
    }
}
