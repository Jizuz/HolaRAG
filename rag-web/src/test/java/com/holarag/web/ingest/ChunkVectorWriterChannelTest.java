package com.holarag.web.ingest;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.chunk.ChunkRecord;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorChannelState;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorPoint;
import com.holarag.core.vector.VectorValidator;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 多通道分片向量写入测试。
 *
 * <p>写入链路：<b>分片正文 → 各通道各自的 Embedding → 各通道各自的 collection → 标记 vector_indexed</b>。
 *
 * <p>重点验证<b>失败语义</b>：
 * <ul>
 *   <li>部分通道失败 → 不阻塞入库（否则一个长期不可用的备用通道会把入库链路永久堵死）；</li>
 *   <li>全部通道失败 → 向上传播（消息不被确认 → 重投）；</li>
 *   <li>每个通道写入的是<b>自己模型算的向量</b>——混写会静默污染索引。</li>
 * </ul>
 */
class ChunkVectorWriterChannelTest {

    private final RecordingChunkRepository chunkRepository = new RecordingChunkRepository();
    private final RecordingVectorState channelState = new RecordingVectorState();

    @Test
    @DisplayName("分片向量写入全部启用通道，各用各的模型")
    void writesToEveryEnabledChannel() {
        StubChannel dashscope = new StubChannel("dashscope", new float[]{0.1f, 0.2f});
        StubChannel ollama = new StubChannel("ollama", new float[]{0.3f, 0.4f});

        new ChunkVectorWriter(List.of(dashscope, ollama), chunkRepository,
                new VectorValidator(), channelState)
                .accept(event());

        assertThat(dashscope.index.upserted).hasSize(1);
        assertThat(ollama.index.upserted).hasSize(1);
        // 各通道写入的是自己模型算出来的向量（不是同一个）
        assertThat(dashscope.index.upserted.get(0).vector()).containsExactly(0.1f, 0.2f);
        assertThat(ollama.index.upserted.get(0).vector()).containsExactly(0.3f, 0.4f);
        assertThat(channelState.marked).containsExactlyInAnyOrder("chunk-1|dashscope", "chunk-1|ollama");
        assertThat(chunkRepository.marked).containsExactly("chunk-1");
    }

    @Test
    @DisplayName("备用通道失败不阻塞入库，失败通道的状态留缺口")
    void secondaryFailureDoesNotBlockIngest() {
        StubChannel dashscope = new StubChannel("dashscope", new float[]{0.1f, 0.2f});
        StubChannel ollama = new StubChannel("ollama", new float[]{0.3f, 0.4f});
        ollama.failWith = new IllegalStateException("本地模型不可用");

        new ChunkVectorWriter(List.of(dashscope, ollama), chunkRepository,
                new VectorValidator(), channelState)
                .accept(event());

        // 主通道写成功 → 入库正常完成
        assertThat(chunkRepository.marked).containsExactly("chunk-1");
        // 备用通道的状态留缺口（没有它的记录）→ 回填任务据此补齐
        assertThat(channelState.marked).containsExactly("chunk-1|dashscope");
    }

    @Test
    @DisplayName("全部通道失败时向上传播，消息不被确认")
    void allChannelsFailingPropagates() {
        StubChannel dashscope = new StubChannel("dashscope", new float[]{0.1f, 0.2f});
        dashscope.failWith = new IllegalStateException("云端不可用");
        StubChannel ollama = new StubChannel("ollama", new float[]{0.3f, 0.4f});
        ollama.failWith = new IllegalStateException("本地不可用");

        ChunkVectorWriter writer = new ChunkVectorWriter(List.of(dashscope, ollama), chunkRepository,
                new VectorValidator(), channelState);

        assertThatThrownBy(() -> writer.accept(event()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("云端不可用");
        assertThat(chunkRepository.marked).isEmpty();
    }

    @Test
    @DisplayName("非法向量被丢弃——不写、不标记、不抛异常")
    void invalidVectorIsDiscarded() {
        StubChannel dashscope = new StubChannel("dashscope", new float[]{Float.NaN, 0.2f});

        new ChunkVectorWriter(List.of(dashscope), chunkRepository,
                new VectorValidator(), channelState)
                .accept(event());

        assertThat(dashscope.index.upserted).isEmpty();
        assertThat(chunkRepository.marked).isEmpty();
        assertThat(channelState.marked).isEmpty();
    }

    private static ChunkIndexEvent event() {
        return new ChunkIndexEvent("chunk-1", "doc-1", 1L,
                "分片正文", "tenant-1", "hr", List.of("tag-a"), List.of("group-a"));
    }

    /** 通道替身。 */
    static final class StubChannel implements VectorChannel {

        private final String id;
        private final float[] vector;
        final RecordingVectorIndex index = new RecordingVectorIndex();
        RuntimeException failWith;

        StubChannel(String id, float[] vector) {
            this.id = id;
            this.vector = vector;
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
            if (failWith != null) {
                throw failWith;
            }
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

    /** 通道级写入状态替身。 */
    static final class RecordingVectorState implements VectorChannelState {

        final List<String> marked = new ArrayList<>();

        @Override
        public void markIndexed(String chunkId, String channelId) {
            marked.add(chunkId + "|" + channelId);
        }

        @Override
        public List<String> listMissingChunkIds(String channelId, int limit) {
            return List.of();
        }

        @Override
        public long countIndexed(String channelId) {
            return marked.size();
        }
    }

    /** 权威源替身。 */
    static final class RecordingChunkRepository implements ChunkRepository {

        final List<String> marked = new ArrayList<>();

        @Override
        public List<ChunkRecord> findByIds(List<String> chunkIds) {
            return List.of();
        }

        @Override
        public void markVectorIndexed(String chunkId) {
            marked.add(chunkId);
        }
    }
}
