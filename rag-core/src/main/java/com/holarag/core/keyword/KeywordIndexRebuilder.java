package com.holarag.core.keyword;

import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.IndexableChunk;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 关键词索引全量重建（从权威源回填）。
 *
 * <p>ES 是派生索引：索引 mapping 与过滤语义不符时（老索引 / 手工建的索引），
 * 必须<b>重建 + 回填</b>，否则关键词召回恒为空——
 * 表现为「上传成功、索引里有分片、接口 200，但一条都召不回来」。
 */
public class KeywordIndexRebuilder {

    private static final Logger log = LoggerFactory.getLogger(KeywordIndexRebuilder.class);

    private final ChunkIndexSource source;
    private final EsIndexManager esIndexManager;

    public KeywordIndexRebuilder(ChunkIndexSource source, EsIndexManager esIndexManager) {
        this.source = source;
        this.esIndexManager = esIndexManager;
    }

    /**
     * 重建关键词索引并回填全部分片。
     *
     * @return 回填的分片数
     */
    public int rebuildAll() {
        List<IndexableChunk> chunks = source.loadActiveChunks();
        Map<String, Map<String, Object>> documents = new LinkedHashMap<>();
        for (IndexableChunk chunk : chunks) {
            documents.put(chunk.chunkId(), EsIndexManager.chunkDocument(
                    chunk.chunkId(), chunk.docId(), chunk.version(), chunk.content(),
                    chunk.tenantId(), chunk.bizDomain(), chunk.permissionTags(), chunk.aclGroups()));
        }
        int count = esIndexManager.rebuildFromAuthoritativeSource(documents);
        log.warn("[KeywordIndexRebuilder] 索引已重建并回填 count={}", count);
        return count;
    }
}
