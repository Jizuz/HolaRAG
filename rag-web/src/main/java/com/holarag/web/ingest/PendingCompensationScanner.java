package com.holarag.web.ingest;

import com.holarag.mq.producer.MessageSender;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * PENDING 补偿扫描（§2.5.1 第三道兜底）。
 *
 * <p><b>覆盖什么</b>：RocketMQ 回查次数耗尽（{@code transactionCheckMax} 默认 15 次）
 * 后 Broker 丢弃消息，文档永远停在 {@code status='PENDING'}，
 * 不会被解析、切分、索引——而链路上没有别的环节会捞它。
 * §2.5.4 的对账任务比对 chunk_id 集合，<b>发现不了这种整链断流</b>。
 *
 * <p><b>怎么判定</b>：
 * <ul>
 *   <li>{@code tx_log} 有 COMMITTED 的 UPSERT 记录 → 事务已提交但消息未被消费 → 重新投递；</li>
 *   <li>{@code tx_log} 无对应记录 → 事务未提交，文档本不该处于 PENDING → 告警人工介入。</li>
 * </ul>
 *
 * <p><b>为什么用普通消息重投</b>：事务消息不支持批量与延时；且重新投递若走事务消息，
 * 会再次写 {@code tx_log} 并撞唯一键 {@code (aggregate_id, version, operation)}。
 */
public class PendingCompensationScanner implements PendingCompensationScan {

    private static final Logger log = LoggerFactory.getLogger(PendingCompensationScanner.class);

    /** 待处理状态。 */
    private static final String STATUS_PENDING = "PENDING";

    /** 上传操作。 */
    private static final String OPERATION_UPSERT = "UPSERT";

    /** 事务已提交。 */
    private static final String TX_COMMITTED = "COMMITTED";

    private final JdbcTemplate jdbcTemplate;
    private final NamedParameterJdbcTemplate namedJdbcTemplate;
    private final MessageSender messageSender;
    private final String topic;
    private final Duration threshold;
    private final int batchSize;

    public PendingCompensationScanner(JdbcTemplate jdbcTemplate,
                                     MessageSender messageSender,
                                     String topic,
                                     Duration threshold,
                                     int batchSize) {
        this.jdbcTemplate = jdbcTemplate;
        this.namedJdbcTemplate = new NamedParameterJdbcTemplate(jdbcTemplate);
        this.messageSender = messageSender;
        this.topic = topic;
        this.threshold = threshold;
        this.batchSize = batchSize;
    }

    /**
     * 执行一次扫描。
     *
     * @return 扫描结果（扫描数 / 重新投递数 / 需人工介入数）
     */
    public CompensationReport scan() {
        Instant cutoff = Instant.now().minus(threshold);
        List<PendingDoc> pending = jdbcTemplate.query("""
                SELECT doc_id, version FROM doc_info
                WHERE status = ? AND updated_at < ?
                ORDER BY updated_at
                LIMIT ?
                """,
                (rs, rowNum) -> new PendingDoc(rs.getString("doc_id"), rs.getLong("version")),
                STATUS_PENDING, Timestamp.from(cutoff), batchSize);

        if (pending.isEmpty()) {
            return new CompensationReport(0, 0, 0, List.of());
        }

        Map<String, String> payloads = loadCommittedPayloads(pending);
        int republished = 0;
        List<String> alerted = new ArrayList<>();
        for (PendingDoc doc : pending) {
            String payload = payloads.get(key(doc.docId(), doc.version()));
            if (payload == null) {
                // 事务未提交，文档本不该处于 PENDING：告警并计入人工介入清单
                alerted.add(doc.docId());
                log.error("[Compensation] 文档处于 PENDING 但无已提交事务记录，需人工介入 docId={} version={}",
                        doc.docId(), doc.version());
                continue;
            }
            try {
                messageSender.send(topic, OPERATION_UPSERT, payload);
                republished++;
            } catch (RuntimeException e) {
                // 投递失败不影响本批其它文档；下一轮扫描会再捞一次（幂等）
                log.error("[Compensation] 重新投递失败 docId={}: {}", doc.docId(), e.getMessage());
            }
        }

        log.info("[Compensation] 补偿扫描完成 scanned={} republished={} manualIntervention={}",
                pending.size(), republished, alerted.size());
        return new CompensationReport(pending.size(), republished, alerted.size(), alerted);
    }

    /**
     * 批量取已提交事务的载荷（避免逐条查询）。
     */
    private Map<String, String> loadCommittedPayloads(List<PendingDoc> pending) {
        List<String> docIds = pending.stream().map(PendingDoc::docId).distinct().toList();
        Map<String, String> byKey = new HashMap<>();
        // 用命名参数展开 IN 列表：JdbcTemplate 的位置参数只在「首个且唯一参数」时展开数组，
        // 后面再带其它参数时不会展开——IN 查询会静默查不到任何行
        MapSqlParameterSource params = new MapSqlParameterSource("ids", docIds);
        params.addValue("operation", OPERATION_UPSERT);
        params.addValue("status", TX_COMMITTED);
        namedJdbcTemplate.query("""
                SELECT aggregate_id, version, payload FROM tx_log
                WHERE aggregate_id IN (:ids) AND operation = :operation AND status = :status
                """,
                params,
                rs -> {
                    byKey.put(key(rs.getString("aggregate_id"), rs.getLong("version")),
                            rs.getString("payload"));
                });
        return byKey;
    }

    private static String key(String docId, long version) {
        return docId + "#" + version;
    }

    /**
     * 待处理文档。
     */
    public record PendingDoc(String docId, long version) {
    }

}
