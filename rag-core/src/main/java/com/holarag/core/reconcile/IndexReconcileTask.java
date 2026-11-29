package com.holarag.core.reconcile;

import com.holarag.core.keyword.EsIndexManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 索引对账任务：比对权威源与 ES 派生索引的分片集合，修复差异。
 *
 * <p><b>两类差异</b>（README §7.4）：
 * <ul>
 *   <li><b>缺失</b>：权威源有 ACTIVE 分片，ES 没有 → 补写；</li>
 *   <li><b>多余</b>：ES 有，权威源没有 ACTIVE 记录 → 删除。</li>
 * </ul>
 *
 * <p>差异数超过阈值（默认 0.1% 或绝对数 100）时<b>必须告警，不允许只静默修复</b>。
 *
 * <p><b>多实例互斥</b>：本任务由定时器触发，多实例下需经分布式锁保证同一时刻
 * 只有一个实例执行，否则会并发重建索引。
 */
public class IndexReconcileTask {

    private static final Logger log = LoggerFactory.getLogger(IndexReconcileTask.class);

    /** 差异绝对数阈值。 */
    public static final int COUNT_THRESHOLD = 100;

    /** 差异比例阈值。 */
    public static final double RATIO_THRESHOLD = 0.001d;

    private final EsIndexManager esIndexManager;
    private final AuthoritativeChunkSource authoritativeSource;

    public IndexReconcileTask(EsIndexManager esIndexManager,
                               AuthoritativeChunkSource authoritativeSource) {
        this.esIndexManager = esIndexManager;
        this.authoritativeSource = authoritativeSource;
    }

    /**
     * 执行一次对账并修复。
     *
     * @return 对账结果
     */
    public ReconcileResult reconcile() {
        Set<String> authoritativeIds = new LinkedHashSet<>(authoritativeSource.activeChunkIds());
        Set<String> esIds = new LinkedHashSet<>(esIndexManager.listChunkIds());

        List<String> missing = new ArrayList<>(authoritativeIds);
        missing.removeAll(esIds);

        List<String> extra = new ArrayList<>(esIds);
        extra.removeAll(authoritativeIds);

        ReconcileResult result = new ReconcileResult(missing, extra, authoritativeIds.size());

        if (!missing.isEmpty()) {
            log.warn("[Reconcile] 缺失分片 {} 个，补写 ES", missing.size());
            esIndexManager.bulkIndex(authoritativeSource.chunkDocuments(missing));
        }
        if (!extra.isEmpty()) {
            log.warn("[Reconcile] 多余分片 {} 个，从 ES 删除", extra.size());
            esIndexManager.deleteChunks(extra);
        }

        result.setRepaired(missing.size() + extra.size());
        result.setThresholdExceeded(result.exceededThreshold());
        if (result.thresholdExceeded()) {
            log.error("[Reconcile] 差异超阈值（缺失={} 多余={}），需人工介入",
                    missing.size(), extra.size());
        }
        return result;
    }

    /**
     * 权威源分片供给方（实现方从 MySQL 读取）。
     */
    public interface AuthoritativeChunkSource {

        /**
         * 权威源中有效（ACTIVE）的分片 ID 集合。
         */
        Set<String> activeChunkIds();

        /**
         * 按分片 ID 集合取分片文档（用于补写 ES）。
         */
        Map<String, Map<String, Object>> chunkDocuments(Collection<String> chunkIds);
    }
}
