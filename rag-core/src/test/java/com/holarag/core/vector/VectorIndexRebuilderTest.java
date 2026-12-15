package com.holarag.core.vector;

import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.IndexableChunk;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 通道级向量回填测试。
 *
 * <p>回填是容灾链的<b>最后一环</b>：启用备用通道时它的 collection 是空的，
 * 此时故障转移会切到一个空索引——返回 0 条，比不做容灾更糟。
 */
class VectorIndexRebuilderTest {

    @Test
    @DisplayName("从权威源回填指定通道的 collection")
    void rebuildAllWritesIntoTheChannelCollection() {
        StubChannel channel = new StubChannel("ollama");
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "权限过滤前置", "t1", "hr",
                        List.of("tag"), List.of("grp")),
                new IndexableChunk("c2", "d1", 1L, "向量入库", "t1", "hr",
                        List.of("tag"), List.of("grp"))));

        int written = new VectorIndexRebuilder(source, channel, new VectorValidator(),
                new StubState()).rebuildAll();

        assertThat(written).isEqualTo(2);
        assertThat(channel.index.upserted).hasSize(2);
        assertThat(channel.index.upserted.get(0).chunkId()).isEqualTo("c1");
        assertThat(channel.index.upserted.get(0).vector()).containsExactly(0.1f, 0.2f);
    }

    @Test
    @DisplayName("回填可重复执行——按标识覆盖，不产生重复条目")
    void rebuildIsIdempotent() {
        StubChannel channel = new StubChannel("ollama");
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "正文", "t1", "hr", List.of(), List.of())));

        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), new StubState());
        rebuilder.rebuildAll();
        rebuilder.rebuildAll();

        // 每次写入都是覆盖同一个 chunk_id，索引里仍然只有一条
        assertThat(channel.index.upserted).hasSize(2);
        assertThat(channel.index.upserted).extracting(VectorPoint::chunkId)
                .containsExactly("c1", "c1");
    }

    @Test
    @DisplayName("缺口回填只补缺失的分片")
    void backfillMissingOnlyFillsTheGap() {
        StubChannel channel = new StubChannel("ollama");
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "正文一", "t1", "hr", List.of(), List.of()),
                new IndexableChunk("c2", "d1", 1L, "正文二", "t1", "hr", List.of(), List.of())));
        StubState state = new StubState();
        state.missing = List.of("c2");

        int written = new VectorIndexRebuilder(source, channel, new VectorValidator(), state)
                .backfillMissing(100);

        assertThat(written).isEqualTo(1);
        assertThat(channel.index.upserted).extracting(VectorPoint::chunkId).containsExactly("c2");
    }

    @Test
    @DisplayName("非法向量被丢弃，不写入集合")
    void invalidVectorIsNotWritten() {
        StubChannel channel = new StubChannel("ollama");
        channel.vector = new float[]{Float.NaN, 0.2f};
        StubSource source = new StubSource(List.of(
                new IndexableChunk("c1", "d1", 1L, "正文", "t1", "hr", List.of(), List.of())));

        int written = new VectorIndexRebuilder(source, channel, new VectorValidator(),
                new StubState()).rebuildAll();

        assertThat(written).isZero();
        assertThat(channel.index.upserted).isEmpty();
    }

    @Test
    @DisplayName("缺少通道状态时无法定位缺口，明确报错而不是静默全量重算")
    void missingStateIsRejected() {
        StubChannel channel = new StubChannel("ollama");
        StubSource source = new StubSource(List.of());

        VectorIndexRebuilder rebuilder = new VectorIndexRebuilder(source, channel,
                new VectorValidator(), null);

        assertThatThrownBy(() -> rebuilder.backfillMissing(10))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("缺口");
    }

    /** 通道替身。 */
    static final class StubChannel implements VectorChannel {

        private final String id;
        float[] vector = new float[]{0.1f, 0.2f};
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
            return vector.length;
        }

        @Override
        public float[] embed(String query) {
            return vector;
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
}
