package com.holarag.web.ingest;

import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.IndexableChunk;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorChannelState;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorIndexRebuilder;
import com.holarag.core.vector.VectorIndexRebuilders;
import com.holarag.core.vector.VectorPoint;
import com.holarag.core.vector.VectorValidator;

import com.holarag.web.lock.TaskLock;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 通道级回填任务的测试。
 *
 * <p><b>关键点是「任务真的会执行」</b>：既有的定时任务因为互斥锁表缺失而一直静默跳过，
 * 功能上表现为「兜底机制从没生效过」。这里验证任务在被触发时确实会去补缺口。
 */
class VectorChannelBackfillTaskTest {

    @Test
    @DisplayName("任务被触发时按缺口回填各通道")
    void taskBackfillsGaps() {
        StubChannel channel = new StubChannel("ollama");
        StubState state = new StubState();
        state.missing = List.of("c1", "c2");
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "正文一", "t1", "hr", List.of(), List.of()),
                new IndexableChunk("c2", "d1", 1L, "正文二", "t1", "hr", List.of(), List.of())));
        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), state);

        VectorChannelBackfillTask task = new VectorChannelBackfillTask(
                new VectorIndexRebuilders(List.of(rebuilder)), new StubTaskLock(), 100);
        task.run();

        assertThat(channel.index.upserted).hasSize(2);
        assertThat(channel.index.upserted).extracting(VectorPoint::chunkId)
                .containsExactly("c1", "c2");
    }

    @Test
    @DisplayName("拿不到互斥锁时本次跳过，不并发执行")
    void skipsWhenLockUnavailable() {
        StubChannel channel = new StubChannel("ollama");
        StubState state = new StubState();
        state.missing = List.of("c1");
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "正文", "t1", "hr", List.of(), List.of())));
        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), state);

        new VectorChannelBackfillTask(new VectorIndexRebuilders(List.of(rebuilder)),
                new StubTaskLock(false), 100).run();

        assertThat(channel.index.upserted).isEmpty();
    }

    /** 通道替身。 */
    static final class StubChannel implements VectorChannel {

        private final String id;
        final RecordingVectorIndex index = new RecordingVectorIndex();

        StubChannel(String id) {
            this.id = id;
        }

        @Override
        public String id() {
            return id;
        }

        @Override
        public int dimension() {
            return 2;
        }

        @Override
        public float[] embed(String query) {
            return new float[]{0.1f, 0.2f};
        }

        @Override
        public VectorIndex index() {
            return index;
        }
    }

    /** 索引替身。 */
    static final class RecordingVectorIndex implements VectorIndex {

        final List<VectorPoint> upserted = new ArrayList<>();

        @Override
        public List<VectorHit> query(float[] vector, int topK, Map<String, Object> filter) {
            return List.of();
        }

        @Override
        public void upsertBatch(List<VectorPoint> points) {
            upserted.addAll(points);
        }

        @Override
        public void deleteByIds(List<String> chunkIds) {
        }
    }

    /** 权威源替身。 */
    static final class StubSource implements ChunkIndexSource {

        private final List<IndexableChunk> chunks;

        StubSource(List<IndexableChunk> chunks) {
            this.chunks = chunks;
        }

        @Override
        public List<IndexableChunk> loadActiveChunks() {
            return chunks;
        }

        @Override
        public List<IndexableChunk> loadChunksByIds(Collection<String> chunkIds) {
            List<IndexableChunk> result = new ArrayList<>();
            for (IndexableChunk chunk : chunks) {
                if (chunkIds.contains(chunk.chunkId())) {
                    result.add(chunk);
                }
            }
            return result;
        }
    }

    /** 通道状态替身。 */
    static final class StubState implements VectorChannelState {

        final List<String> marked = new ArrayList<>();
        List<String> missing = List.of();

        @Override
        public void markIndexed(String chunkId, String channelId) {
            marked.add(chunkId + "|" + channelId);
        }

        @Override
        public List<String> listMissingChunkIds(String channelId, int limit) {
            return missing;
        }

        @Override
        public long countIndexed(String channelId) {
            return marked.size();
        }
    }

    /** 锁替身。 */
    static final class StubTaskLock implements TaskLock {

        private final boolean acquirable;

        StubTaskLock() {
            this(true);
        }

        StubTaskLock(boolean acquirable) {
            this.acquirable = acquirable;
        }

        @Override
        public boolean tryLock(String taskName) {
            return acquirable;
        }

        @Override
        public void unlock(String taskName) {
        }
    }
}
