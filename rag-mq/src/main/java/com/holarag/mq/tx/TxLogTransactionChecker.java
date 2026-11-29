package com.holarag.mq.tx;

import org.apache.rocketmq.client.apis.message.MessageView;
import org.apache.rocketmq.client.apis.producer.TransactionChecker;
import org.apache.rocketmq.client.apis.producer.TransactionResolution;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 事务回查器：依据持久化的 {@code tx_log} 给出确定结论。
 *
 * <p><b>关键约定</b>：查不到记录时返回 {@link TransactionResolution#UNKNOWN}，
 * 而<b>不是</b> {@link TransactionResolution#ROLLBACK}。原因：
 * <ul>
 *   <li>本地事务可能仍在进行中（尚未落库），此时判 ROLLBACK 会丢弃合法消息；</li>
 *   <li>UNKNOWN 会让 Broker 按 {@code transactionCheckInterval} 继续回查，
 *       而 ROLLBACK 是终态——误判不可挽回。</li>
 * </ul>
 *
 * <p>存储层异常时同样返回 UNKNOWN：查询失败不等于事务未提交。
 */
public class TxLogTransactionChecker implements TransactionChecker {

    private static final Logger log = LoggerFactory.getLogger(TxLogTransactionChecker.class);

    /** 消息中承载事务 ID 的 key 名。 */
    public static final String TX_ID_KEY = "tx_id";

    private final TxLogStore store;

    public TxLogTransactionChecker(TxLogStore store) {
        this.store = store;
    }

    @Override
    public TransactionResolution check(MessageView messageView) {
        Optional<String> txId = extractTxId(messageView);
        if (txId.isEmpty()) {
            log.warn("[TxCheck] 消息缺少事务标识，无法判定，返回 UNKNOWN");
            return TransactionResolution.UNKNOWN;
        }

        try {
            Optional<TxLogRecord> record = store.findByTxId(txId.get());
            if (record.isEmpty()) {
                log.warn("[TxCheck] 未查到事务记录 txId={}，返回 UNKNOWN 等待继续回查", txId.get());
                return TransactionResolution.UNKNOWN;
            }
            TxLogRecord found = record.get();
            return switch (found.status()) {
                case COMMITTED -> TransactionResolution.COMMIT;
                case ROLLBACK -> TransactionResolution.ROLLBACK;
            };
        } catch (RuntimeException e) {
            log.error("[TxCheck] 查询事务记录失败 txId={}，返回 UNKNOWN: {}", txId.get(), e.getMessage());
            return TransactionResolution.UNKNOWN;
        }
    }

    /**
     * 从消息的 keys 或属性中提取事务 ID。
     *
     * <p>生产端把 {@code tx_id} 写入消息 keys，回查时据此定位事务记录。
     */
    private Optional<String> extractTxId(MessageView messageView) {
        if (messageView == null) {
            return Optional.empty();
        }
        var keys = messageView.getKeys();
        if (keys != null) {
            for (String key : keys) {
                if (key != null && !key.isBlank()) {
                    return Optional.of(key);
                }
            }
        }
        var properties = messageView.getProperties();
        if (properties != null) {
            String value = properties.get(TX_ID_KEY);
            if (value != null && !value.isBlank()) {
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }
}
