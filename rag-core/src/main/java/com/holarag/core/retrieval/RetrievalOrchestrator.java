package com.holarag.core.retrieval;

import com.holarag.core.keyword.KeywordHit;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.vector.VectorHit;
import com.holarag.core.vector.VectorIndex;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 双路召回编排：稠密向量 + 关键词（BM25），RRF 融合。
 *
 * <p>两条硬约束（对应 README §2.4 与 §7.2）：
 * <ol>
 *   <li><b>两路过滤条件必须同构</b>——本类把同一份 filter 原样传给两路，
 *       任一路漏掉权限过滤都会让无权内容挤占 top_k 名额；</li>
 *   <li><b>单路不可用不导致整体失败</b>——降级为单路并标注 {@code degraded} 与
 *       {@code mode}；两路均不可用时返回 {@code mode=NONE}，不编造结果。</li>
 * </ol>
 */
public class RetrievalOrchestrator {

    private static final Logger log = LoggerFactory.getLogger(RetrievalOrchestrator.class);

    /** RRF 平滑常数，标准取值 60。 */
    public static final int RRF_K = 60;

    private final VectorIndex vectorIndex;
    private final KeywordIndex keywordIndex;
    private final QueryEmbeddingProvider embeddingProvider;

    public RetrievalOrchestrator(VectorIndex vectorIndex, KeywordIndex keywordIndex) {
        this(vectorIndex, keywordIndex, query -> new float[0]);
    }

    public RetrievalOrchestrator(VectorIndex vectorIndex,
                                 KeywordIndex keywordIndex,
                                 QueryEmbeddingProvider embeddingProvider) {
        this.vectorIndex = vectorIndex;
        this.keywordIndex = keywordIndex;
        this.embeddingProvider = embeddingProvider;
    }

    /**
     * 执行检索。
     *
     * @param query  查询词
     * @param topK   返回条数
     * @param filter 两路共用的过滤条件
     */
    public RetrievalResult retrieve(String query, int topK, Map<String, Object> filter) {
        return retrieve(query, topK, filter, Long.MAX_VALUE);
    }

    /**
     * 带截止时间的检索。
     *
     * <p><b>预算耗尽即跳过后续通路</b>，而不是继续发起注定超时的外部调用；
     * 已召回的结果照常返回（部分结果），并标注降级。
     *
     * @param deadlineNanos 截止时间（{@link System#nanoTime()} 口径），{@code Long.MAX_VALUE} 表示不限
     */
    public RetrievalResult retrieve(String query, int topK, Map<String, Object> filter,
                                    long deadlineNanos) {
        Map<String, Object> sharedFilter = filter == null ? Map.of() : filter;
        boolean singleChar = isSingleCharQuery(query);

        List<VectorHit> vectorHits = List.of();
        List<KeywordHit> keywordHits = List.of();
        boolean vectorFailed = false;
        boolean keywordFailed = false;

        // 稠密向量通路：Embedding 不可用时降级
        if (budgetExhausted(deadlineNanos)) {
            vectorFailed = true;
            log.info("[Retrieval] 时间预算已耗尽，跳过向量通路 query={}", query);
        } else {
            try {
                float[] vector = embeddingProvider.embed(query);
                vectorHits = vectorIndex.query(vector, topK, sharedFilter);
            } catch (RuntimeException e) {
                vectorFailed = true;
                log.warn("[Retrieval] 向量通路失败，降级处理: {}", e.getMessage());
            }
        }

        // 关键词通路：单字 query 跳过（中文分词器对单字匹配不稳定）
        if (!singleChar) {
            if (budgetExhausted(deadlineNanos)) {
                keywordFailed = true;
                log.info("[Retrieval] 时间预算已耗尽，跳过关键词通路 query={}", query);
            } else {
                try {
                    keywordHits = keywordIndex.search(query, topK, sharedFilter);
                } catch (RuntimeException e) {
                    keywordFailed = true;
                    log.warn("[Retrieval] 关键词通路失败，降级处理: {}", e.getMessage());
                }
            }
        } else {
            log.info("[Retrieval] 单字 query 跳过关键词通路，降级为纯向量召回: query={}", query);
        }

        RetrievalMode mode = resolveMode(vectorHits, keywordHits, vectorFailed, keywordFailed, singleChar);
        boolean degraded = mode != RetrievalMode.BOTH;

        if (mode == RetrievalMode.NONE) {
            log.error("[Retrieval] 两路召回均不可用，返回空结果（不编造）: query={}", query);
            return new RetrievalResult(List.of(), true, RetrievalMode.NONE,
                    vectorHits.size(), keywordHits.size());
        }

        List<RetrievedChunk> fused = rrfFuse(vectorHits, keywordHits, topK);
        return new RetrievalResult(fused, degraded, mode, vectorHits.size(), keywordHits.size());
    }

    /**
     * 时间预算是否已耗尽。
     */
    private static boolean budgetExhausted(long deadlineNanos) {
        return deadlineNanos != Long.MAX_VALUE && System.nanoTime() >= deadlineNanos;
    }

    /**
     * 判定实际生效的召回通路。
     *
     * <p>注意「通路失败」与「通路正常但无命中」是两回事：后者不算降级。
     */
    private RetrievalMode resolveMode(List<VectorHit> vectorHits,
                                      List<KeywordHit> keywordHits,
                                      boolean vectorFailed,
                                      boolean keywordFailed,
                                      boolean singleChar) {
        boolean vectorUsable = !vectorFailed;
        boolean keywordUsable = !keywordFailed && !singleChar;

        if (vectorUsable && keywordUsable) {
            return RetrievalMode.BOTH;
        }
        if (vectorUsable) {
            return RetrievalMode.VECTOR_ONLY;
        }
        if (keywordUsable) {
            return RetrievalMode.KEYWORD_ONLY;
        }
        return RetrievalMode.NONE;
    }

    /**
     * RRF 融合：score(d) = Σ 1/(k + rank_i(d))，rank 从 1 计。
     */
    private List<RetrievedChunk> rrfFuse(List<VectorHit> vectorHits,
                                         List<KeywordHit> keywordHits,
                                         int topK) {
        Map<String, Double> scores = new LinkedHashMap<>();
        for (int i = 0; i < vectorHits.size(); i++) {
            scores.merge(vectorHits.get(i).chunkId(), 1.0d / (RRF_K + i + 1), Double::sum);
        }
        for (int i = 0; i < keywordHits.size(); i++) {
            scores.merge(keywordHits.get(i).chunkId(), 1.0d / (RRF_K + i + 1), Double::sum);
        }

        List<Map.Entry<String, Double>> entries = new ArrayList<>(scores.entrySet());
        entries.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));

        return entries.stream()
                .limit(topK)
                .map(e -> new RetrievedChunk(e.getKey(), e.getValue()))
                .toList();
    }

    /**
     * 判断是否为单字符 query。中文分词器对单字匹配不稳定，须降级为纯向量通路，
     * 否则会返回空集（表现为「搜不到」）。
     */
    private boolean isSingleCharQuery(String query) {
        if (query == null) {
            return false;
        }
        String trimmed = query.trim();
        return trimmed.codePointCount(0, trimmed.length()) == 1;
    }

    /**
     * 查询向量化提供方。生产实现调用 EmbeddingModel；测试可注入空实现。
     */
    @FunctionalInterface
    public interface QueryEmbeddingProvider {
        float[] embed(String query);
    }
}
