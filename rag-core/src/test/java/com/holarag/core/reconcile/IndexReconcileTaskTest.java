package com.holarag.core.reconcile;

import com.holarag.core.keyword.EsIndexManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 索引对账任务测试（TDD 红阶段）。
 *
 * <p>验证三类差异的识别与修复，以及超阈值必须告警。
 */
class IndexReconcileTaskTest {

    @Test
    @DisplayName("权威源缺失的分片被补写到 ES")
    void repairsMissingChunks() {
        FakeEsIndexManager es = new FakeEsIndexManager();
        es.existingIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2"));

        FakeAuthoritativeSource source = new FakeAuthoritativeSource();
        source.activeIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2", "chunk-3"));

        IndexReconcileTask task = new IndexReconcileTask(es, source);
        ReconcileResult result = task.reconcile();

        assertThat(result.missing()).containsExactly("chunk-3");
        assertThat(result.extra()).isEmpty();
        assertThat(es.bulkIndexed).containsExactly("chunk-3");
    }

    @Test
    @DisplayName("ES 中多余的分片被删除")
    void removesExtraChunks() {
        FakeEsIndexManager es = new FakeEsIndexManager();
        es.existingIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2", "chunk-obsolete"));

        FakeAuthoritativeSource source = new FakeAuthoritativeSource();
        source.activeIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2"));

        IndexReconcileTask task = new IndexReconcileTask(es, source);
        ReconcileResult result = task.reconcile();

        assertThat(result.extra()).containsExactly("chunk-obsolete");
        assertThat(result.missing()).isEmpty();
        assertThat(es.deleted).containsExactly("chunk-obsolete");
    }

    @Test
    @DisplayName("两侧一致时不做任何修复")
    void noRepairWhenConsistent() {
        FakeEsIndexManager es = new FakeEsIndexManager();
        es.existingIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2"));

        FakeAuthoritativeSource source = new FakeAuthoritativeSource();
        source.activeIds = new LinkedHashSet<>(Set.of("chunk-1", "chunk-2"));

        IndexReconcileTask task = new IndexReconcileTask(es, source);
        ReconcileResult result = task.reconcile();

        assertThat(result.missing()).isEmpty();
        assertThat(result.extra()).isEmpty();
        assertThat(result.repaired()).isZero();
        assertThat(es.bulkIndexed).isEmpty();
        assertThat(es.deleted).isEmpty();
    }

    @Test
    @DisplayName("差异超过阈值时标记为需告警")
    void flagsThresholdExceeded() {
        FakeEsIndexManager es = new FakeEsIndexManager();
        es.existingIds = new LinkedHashSet<>(Set.of());

        FakeAuthoritativeSource source = new FakeAuthoritativeSource();
        source.activeIds = new LinkedHashSet<>();
        for (int i = 0; i < 101; i++) {
            source.activeIds.add("chunk-" + i);
        }

        IndexReconcileTask task = new IndexReconcileTask(es, source);
        ReconcileResult result = task.reconcile();

        assertThat(result.thresholdExceeded()).isTrue();
    }

    @Test
    @DisplayName("差异比例超过阈值时标记为需告警")
    void flagsRatioThresholdExceeded() {
        FakeEsIndexManager es = new FakeEsIndexManager();
        es.existingIds = new LinkedHashSet<>(Set.of());

        FakeAuthoritativeSource source = new FakeAuthoritativeSource();
        source.activeIds = new LinkedHashSet<>();
        for (int i = 0; i < 500; i++) {
            source.activeIds.add("chunk-" + i);
        }

        IndexReconcileTask task = new IndexReconcileTask(es, source);
        ReconcileResult result = task.reconcile();

        // 缺失 500 / 权威源 500 = 100% > 0.1%
        assertThat(result.thresholdExceeded()).isTrue();
    }

    /** 记录修复动作的 ES 管理器替身。 */
    static final class FakeEsIndexManager extends EsIndexManager {
        Set<String> existingIds = new LinkedHashSet<>();
        List<String> bulkIndexed = new ArrayList<>();
        List<String> deleted = new ArrayList<>();

        FakeEsIndexManager() {
            super(null, "fake", null);
        }

        @Override
        public List<String> listChunkIds() {
            return new ArrayList<>(existingIds);
        }

        @Override
        public void bulkIndex(Map<String, Map<String, Object>> chunks) {
            bulkIndexed.addAll(chunks.keySet());
            existingIds = new LinkedHashSet<>(existingIds);
            existingIds.addAll(chunks.keySet());
        }

        @Override
        public void deleteChunks(List<String> chunkIds) {
            deleted.addAll(chunkIds);
            existingIds.removeAll(chunkIds);
        }
    }

    /** 权威源替身。 */
    static final class FakeAuthoritativeSource implements IndexReconcileTask.AuthoritativeChunkSource {
        Set<String> activeIds = new LinkedHashSet<>();

        @Override
        public Set<String> activeChunkIds() {
            return activeIds;
        }

        @Override
        public Map<String, Map<String, Object>> chunkDocuments(Collection<String> chunkIds) {
            Map<String, Map<String, Object>> documents = new LinkedHashMap<>();
            for (String id : chunkIds) {
                documents.put(id, Map.of("chunk_id", id));
            }
            return documents;
        }
    }
}
