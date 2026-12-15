package com.holarag.web.ingest;

import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.vector.SimpleVectorChannel;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorIndex;

import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分片向量删除器（对应权威源已置失效的分片）。
 *
 * <p><b>多通道</b>：分片向量可能同时存在于多个 collection（每个模型空间一份），
 * 只删一个会留下「已失效分片仍可被召回」的空洞——回表校验能挡住它，
 * 但那是在召回之后才做的，白白浪费召回名额。
 *
 * <p><b>失败语义</b>：全部通道删除失败 → 向上传播（消息不确认 → 重投）；
 * 部分失败 → 不阻塞（失效分片不会被回填补回来，缺口由对账兜底）。
 */
public class ChunkVectorDeleter implements Consumer<String> {

    private static final Logger log = LoggerFactory.getLogger(ChunkVectorDeleter.class);

    private final List<VectorChannel> channels;

    /**
     * 单通道装配（无容灾链）。
     */
    public ChunkVectorDeleter(VectorIndex vectorIndex) {
        this(List.of(new SimpleVectorChannel(RetrievalOrchestrator.DEFAULT_CHANNEL_ID, 0,
                query -> new float[0], vectorIndex)));
    }

    public ChunkVectorDeleter(List<VectorChannel> channels) {
        this.channels = channels == null ? List.of() : List.copyOf(channels);
    }

    @Override
    public void accept(String chunkId) {
        boolean anySuccess = false;
        RuntimeException firstFailure = null;
        for (VectorChannel channel : channels) {
            try {
                channel.index().deleteByIds(List.of(chunkId));
                anySuccess = true;
                log.info("[VectorDeleter] 分片向量删除完成 chunkId={} channel={}",
                        chunkId, channel.id());
            } catch (RuntimeException e) {
                if (firstFailure == null) {
                    firstFailure = e;
                }
                log.warn("[VectorDeleter] 向量通道删除失败 chunkId={} channel={} reason={}",
                        chunkId, channel.id(), e.getMessage());
            }
        }
        if (!anySuccess && firstFailure != null) {
            throw firstFailure;
        }
    }
}
