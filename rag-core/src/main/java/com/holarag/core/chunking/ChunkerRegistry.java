package com.holarag.core.chunking;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;

/**
 * 分块策略注册表：按文档类型路由。
 *
 * <p><b>未匹配时使用兜底策略</b>，SHALL NOT 中断处理——任何未被专用策略覆盖的
 * 文档类型（含格式误判、解析后重试）都应能被切分，否则入库链路会在此断掉。
 */
public class ChunkerRegistry {

    private static final Logger log = LoggerFactory.getLogger(ChunkerRegistry.class);

    private final List<Chunker> chunkers;
    private final Chunker fallback;

    public ChunkerRegistry(List<Chunker> chunkers, Chunker fallback) {
        this.chunkers = chunkers == null ? List.of() : List.copyOf(chunkers);
        this.fallback = fallback;
    }

    /**
     * 解析出应使用的分块策略。
     *
     * @param docType 文档类型
     * @return 命中的专用策略；未命中时返回兜底策略
     */
    public Chunker resolve(String docType) {
        for (Chunker chunker : chunkers) {
            if (chunker.getSupportDocType().equalsIgnoreCase(docType)) {
                return chunker;
            }
        }
        if (fallback == null) {
            throw new IllegalStateException("无匹配分块策略且未配置兜底策略: docType=" + docType);
        }
        log.debug("[ChunkerRegistry] docType={} 未命中专用策略，使用兜底 {}", docType, fallback.getStrategyName());
        return fallback;
    }

    /**
     * 注册的专用策略数量（不含兜底）。
     */
    public int size() {
        return chunkers.size();
    }
}
