package com.holarag.core.vector;

import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.IndexableChunk;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 通道级向量索引重建（从权威源回填）。
 *
 * <p><b>为什么必须有它</b>：启用一个备用向量通道时，它的 collection 初始是<b>空的</b>。
 * 此时若主通道故障，故障转移会切到一个空索引——<b>返回 0 条，比不做容灾更糟</b>
 * （用户以为「没查到」，实际是「没数据」）。
 * 所以「启用备用通道」必须是「启用 + 回填 + 覆盖率达标」三步，缺一不可。
 *
 * <p>镜像 {@code KeywordIndexRebuilder}（ES 全量重建）的形态：索引是派生索引，
 * 重建必须从权威源（MySQL）回填，不能靠索引自己。
 *
 * <p><b>幂等</b>：按分片标识覆盖写入，可重复执行。
 */
public class VectorIndexRebuilder {

    private static final Logger log = LoggerFactory.getLogger(VectorIndexRebuilder.class);

    /** 单批写入条数。 */
    public static final int DEFAULT_BATCH_SIZE = 64;

    private final ChunkIndexSource source;
    private final VectorChannel channel;
    private final VectorValidator validator;
    private final VectorChannelState channelState;
    private final int batchSize;

    public VectorIndexRebuilder(ChunkIndexSource source,
                                VectorChannel channel,
                                VectorValidator validator,
                                VectorChannelState channelState) {
        this(source, channel, validator, channelState, DEFAULT_BATCH_SIZE);
    }

    public VectorIndexRebuilder(ChunkIndexSource source,
                                VectorChannel channel,
                                VectorValidator validator,
                                VectorChannelState channelState,
                                int batchSize) {
        this.source = source;
        this.channel = channel;
        this.validator = validator == null ? new VectorValidator() : validator;
        this.channelState = channelState;
        this.batchSize = batchSize <= 0 ? DEFAULT_BATCH_SIZE : batchSize;
    }

    /**
     * 本重建器对应的通道标识。
     */
    public String channelId() {
        return channel.id();
    }

    /**
     * 全量回填该通道的 collection。
     *
     * @return 写入的分片数
     */
    public int rebuildAll() {
        List<IndexableChunk> chunks = source.loadActiveChunks();
        int written = write(chunks);
        log.warn("[VectorRebuilder] 通道索引已重建并回填 channel={} count={}",
                channel.id(), written);
        return written;
    }

    /**
     * 补齐该通道缺失的分片（按写入状态找缺口，不做全量重算）。
     *
     * @param limit 最多补齐多少个分片
     * @return 写入的分片数
     */
    public int backfillMissing(int limit) {
        if (channelState == null) {
            throw new IllegalStateException("缺少通道级写入状态，无法定位缺口");
        }
        List<String> missing = channelState.listMissingChunkIds(channel.id(), limit);
        if (missing.isEmpty()) {
            return 0;
        }
        List<IndexableChunk> chunks = source.loadChunksByIds(missing);
        int written = write(chunks);
        log.info("[VectorRebuilder] 缺口回填完成 channel={} missing={} written={}",
                channel.id(), missing.size(), written);
        return written;
    }

    private int write(List<IndexableChunk> chunks) {
        List<VectorPoint> batch = new ArrayList<>(batchSize);
        int written = 0;
        for (IndexableChunk chunk : chunks) {
            VectorPoint point = toPoint(chunk);
            if (point == null) {
                continue;
            }
            batch.add(point);
            if (batch.size() >= batchSize) {
                channel.index().upsertBatch(List.copyOf(batch));
                written += batch.size();
                batch.clear();
            }
        }
        if (!batch.isEmpty()) {
            channel.index().upsertBatch(List.copyOf(batch));
            written += batch.size();
        }
        return written;
    }

    /**
     * 分片 → 向量点。非法向量丢弃并告警（不写、不标状态），由对账兜底。
     */
    private VectorPoint toPoint(IndexableChunk chunk) {
        float[] vector = channel.embed(chunk.content());
        if (!validator.isValid(vector, channel.dimension(),
                "chunkId=" + chunk.chunkId() + " channel=" + channel.id())) {
            log.warn("[VectorRebuilder] 向量校验不通过，回填跳过 chunkId={} channel={}",
                    chunk.chunkId(), channel.id());
            return null;
        }
        if (channelState != null) {
            channelState.markIndexed(chunk.chunkId(), channel.id());
        }
        return new VectorPoint(chunk.chunkId(), chunk.docId(), chunk.version(), vector,
                chunk.tenantId(), chunk.bizDomain(), chunk.permissionTags(), chunk.aclGroups());
    }
}
