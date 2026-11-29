package com.holarag.web.ingest;

import com.holarag.core.vector.VectorIndex;

import java.util.List;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 分片向量删除器（对应权威源已置失效的分片）。
 */
public class ChunkVectorDeleter implements Consumer<String> {

    private static final Logger log = LoggerFactory.getLogger(ChunkVectorDeleter.class);

    private final VectorIndex vectorIndex;

    public ChunkVectorDeleter(VectorIndex vectorIndex) {
        this.vectorIndex = vectorIndex;
    }

    @Override
    public void accept(String chunkId) {
        vectorIndex.deleteByIds(List.of(chunkId));
        log.info("[VectorDeleter] 分片向量删除完成 chunkId={}", chunkId);
    }
}
