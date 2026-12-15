package com.holarag.web.ingest;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.retrieval.RetrievalOrchestrator.QueryEmbeddingProvider;
import com.holarag.core.vector.SimpleVectorChannel;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorChannelState;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorPoint;
import com.holarag.core.vector.VectorValidator;

import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分片向量写入器。
 *
 * <p><b>先写向量、后标记</b>：{@code doc_chunk.vector_indexed} 必须在向量真正写入
 * 之后才置 1——先标记会让对账任务误判「已入向量库」，而实际向量并不存在，
 * 表现为「文档召回率莫名偏低」，极难排查（README §7.5）。
 *
 * <p><b>多通道</b>：每个通道用<b>自己的模型</b>算向量、写<b>自己的 collection</b>——
 * 不同模型的向量空间不可比，混写会静默污染索引。
 *
 * <p><b>失败语义</b>：
 * <ul>
 *   <li><b>全部通道失败</b> → 向上传播 → 消息不被确认 → 重投（既有语义不变）；</li>
 *   <li><b>部分通道失败</b> → 不阻塞入库，失败通道的状态留缺口，
 *       由回填任务（{@link VectorIndexRebuilder}）补齐——
 *       否则一个长期不可用的备用通道会把整条入库链路永久堵死。</li>
 * </ul>
 */
public class ChunkVectorWriter implements Consumer<ChunkIndexEvent> {

    private static final Logger log = LoggerFactory.getLogger(ChunkVectorWriter.class);

    private final List<VectorChannel> channels;
    private final ChunkRepository chunkRepository;
    private final VectorValidator vectorValidator;
    private final VectorChannelState channelState;

    public ChunkVectorWriter(QueryEmbeddingProvider embeddingProvider,
                             VectorIndex vectorIndex,
                             ChunkRepository chunkRepository) {
        this(List.of(new SimpleVectorChannel(RetrievalOrchestrator.DEFAULT_CHANNEL_ID, 0,
                embeddingProvider, vectorIndex)),
                chunkRepository, new VectorValidator(), null);
    }

    public ChunkVectorWriter(QueryEmbeddingProvider embeddingProvider,
                             VectorIndex vectorIndex,
                             ChunkRepository chunkRepository,
                             VectorValidator vectorValidator,
                             int dimension) {
        this(List.of(new SimpleVectorChannel(RetrievalOrchestrator.DEFAULT_CHANNEL_ID, dimension,
                embeddingProvider, vectorIndex)),
                chunkRepository, vectorValidator, null);
    }

    /**
     * 多通道装配。
     *
     * @param channels       向量通道（顺序即优先级）
     * @param chunkRepository 权威源（标记 vector_indexed）
     * @param vectorValidator 向量合法性校验器
     * @param channelState   通道级写入状态（可为 null，此时不记录）
     */
    public ChunkVectorWriter(List<VectorChannel> channels,
                             ChunkRepository chunkRepository,
                             VectorValidator vectorValidator,
                             VectorChannelState channelState) {
        this.channels = channels == null ? List.of() : List.copyOf(channels);
        this.chunkRepository = chunkRepository;
        this.vectorValidator = vectorValidator == null ? new VectorValidator() : vectorValidator;
        this.channelState = channelState;
    }

    @Override
    public void accept(ChunkIndexEvent event) {
        boolean anySuccess = false;
        RuntimeException firstFailure = null;

        for (VectorChannel channel : channels) {
            try {
                float[] vector = channel.embed(event.content());
                if (!vectorValidator.isValid(vector, channel.dimension(),
                        "chunkId=" + event.chunkId() + " channel=" + channel.id())) {
                    // 非法向量：丢弃并告警，<b>不写向量库、不标 vector_indexed</b>
                    // ——写了会静默污染索引（召回变差但不报错），标了则对账会误判「已入向量库」
                    log.warn("[VectorWriter] 向量校验不通过，分片向量被丢弃 chunkId={} channel={}",
                            event.chunkId(), channel.id());
                    continue;
                }
                VectorPoint point = new VectorPoint(event.chunkId(), event.docId(), event.version(),
                        vector, event.tenantId(), event.bizDomain(),
                        event.permissionTags(), event.aclGroups());
                channel.index().upsertBatch(List.of(point));
                if (channelState != null) {
                    channelState.markIndexed(event.chunkId(), channel.id());
                }
                anySuccess = true;
                log.info("[VectorWriter] 分片向量写入完成 chunkId={} docId={} version={} channel={}",
                        event.chunkId(), event.docId(), event.version(), channel.id());
            } catch (RuntimeException e) {
                if (firstFailure == null) {
                    firstFailure = e;
                }
                log.warn("[VectorWriter] 向量通道写入失败 chunkId={} channel={} reason={}",
                        event.chunkId(), channel.id(), e.getMessage());
            }
        }

        if (!anySuccess) {
            if (firstFailure != null) {
                // 全部通道失败 → 向上传播 → 消息不被确认 → 重投
                throw firstFailure;
            }
            // 全部是非法向量：丢弃、不标记、不抛（与既有语义一致）
            log.warn("[VectorWriter] 所有向量通道均未写入，分片留待回填 chunkId={}", event.chunkId());
            return;
        }

        // 至少一个通道写成功即视为「已入向量库」；其余通道的缺口由回填任务补齐
        chunkRepository.markVectorIndexed(event.chunkId());
    }
}
