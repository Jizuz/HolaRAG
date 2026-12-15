package com.holarag.core.retrieval;

import com.holarag.core.auth.Visibility;
import com.holarag.core.chunk.ChunkRecord;
import com.holarag.core.chunk.ChunkRepository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 检索编排：召回 → 回表 → 校验 → 返回权威源正文。
 *
 * <p><b>回表是最后一道闸门</b>：向量索引与 ES 都是可重建的派生索引，
 * 其中可能残留已失效分片、旧版本正文，甚至越权分片——一律以 MySQL 为准。
 *
 * <p><b>校验与过滤条件语义严格一致</b>：某一维度的可见集合为空时，
 * 前置过滤本就不加该条件，回表同样不因该维度剔除——否则会出现
 * 「过滤放行、回表误杀」或反之的不一致。
 */
public class RetrievalService implements RetrievalOperation {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    /** 分片生效状态。 */
    private static final String STATUS_ACTIVE = "ACTIVE";

    /** 全链路时间预算（毫秒）。 */
    public static final int DEFAULT_BUDGET_MILLIS = 800;

    /** 查询词长度上限。 */
    public static final int DEFAULT_MAX_QUERY_LENGTH = 512;

    /** 单次返回正文的总字符上限。 */
    public static final int DEFAULT_MAX_TOTAL_CONTENT_CHARS = 20000;

    private final RetrievalOrchestrator orchestrator;
    private final ChunkRepository chunkRepository;
    private final VisibilityFilterFactory filterFactory;
    private final int budgetMillis;
    private final int maxQueryLength;
    private final int maxTotalContentChars;

    public RetrievalService(RetrievalOrchestrator orchestrator,
                            ChunkRepository chunkRepository,
                            VisibilityFilterFactory filterFactory) {
        this(orchestrator, chunkRepository, filterFactory, DEFAULT_BUDGET_MILLIS,
                DEFAULT_MAX_QUERY_LENGTH, DEFAULT_MAX_TOTAL_CONTENT_CHARS);
    }

    public RetrievalService(RetrievalOrchestrator orchestrator,
                            ChunkRepository chunkRepository,
                            VisibilityFilterFactory filterFactory,
                            int budgetMillis,
                            int maxQueryLength,
                            int maxTotalContentChars) {
        this.orchestrator = orchestrator;
        this.chunkRepository = chunkRepository;
        this.filterFactory = filterFactory;
        this.budgetMillis = budgetMillis;
        this.maxQueryLength = maxQueryLength;
        this.maxTotalContentChars = maxTotalContentChars;
    }

    /**
     * 执行一次检索。
     *
     * @param query      查询词
     * @param topK       返回条数上限
     * @param visibility 服务端解析出的可见范围
     */
    @Override
    public RetrievalOutcome retrieve(String query, int topK, Visibility visibility) {
        Map<String, Object> filter = filterFactory.build(visibility);
        String effectiveQuery = truncateQuery(query);
        long deadline = System.nanoTime() + budgetMillis * 1_000_000L;
        RetrievalResult result = orchestrator.retrieve(effectiveQuery, topK, filter, deadline);

        List<String> chunkIds = result.chunks().stream()
                .map(RetrievedChunk::chunkId)
                .toList();
        Map<String, ChunkRecord> authoritative = new LinkedHashMap<>();
        for (ChunkRecord record : chunkRepository.findByIds(chunkIds)) {
            authoritative.put(record.chunkId(), record);
        }

        List<RetrievedChunkDetail> kept = new ArrayList<>();
        List<RejectedChunk> rejected = new ArrayList<>();
        int remainingChars = maxTotalContentChars;
        for (RetrievedChunk hit : result.chunks()) {
            ChunkRecord record = authoritative.get(hit.chunkId());
            if (record == null) {
                rejected.add(new RejectedChunk(hit.chunkId(), "权威源中不存在该分片"));
                continue;
            }
            String reason = rejectReason(record, visibility);
            if (reason != null) {
                rejected.add(new RejectedChunk(hit.chunkId(), reason));
                continue;
            }
            // 返回体量上限：正文按剩余预算截断，防大 chunk 撑爆上游上下文
            String content = record.content() == null ? "" : record.content();
            if (content.length() > remainingChars) {
                content = remainingChars > 0 ? content.substring(0, remainingChars) : "";
                remainingChars = 0;
                log.info("[RetrievalService] 返回正文触达字符上限，已截断 chunkId={}", hit.chunkId());
            } else {
                remainingChars -= content.length();
            }
            kept.add(new RetrievedChunkDetail(hit.chunkId(), record.docId(), content,
                    record.headingPath(), hit.score()));
        }

        log.info("[RetrievalService] 检索完成 query={} mode={} degraded={} vectorSource={} 命中={} 剔除={}",
                query, result.mode(), result.degraded(), result.vectorSource(),
                kept.size(), rejected.size());
        return new RetrievalOutcome(kept, rejected, result.degraded(), result.mode(),
                result.vectorCandidates(), result.keywordCandidates(), result.vectorSource());
    }

    /**
     * 查询词长度上限：超长截断并记录（截断优于报错——长 query 常是用户误粘大段文本）。
     */
    private String truncateQuery(String query) {
        if (query == null) {
            return query;
        }
        if (query.length() <= maxQueryLength) {
            return query;
        }
        log.info("[RetrievalService] 查询词超长，已截断 originalLength={} limit={}",
                query.length(), maxQueryLength);
        return query.substring(0, maxQueryLength);
    }

    /**
     * 回表校验：返回剔除原因，通过校验时返回 null。
     */
    private static String rejectReason(ChunkRecord record, Visibility visibility) {
        if (!STATUS_ACTIVE.equals(record.status())) {
            return "分片已失效";
        }
        if (record.version() != record.docVersion()) {
            return "分片版本落后于文档当前版本";
        }
        if (visibility == null) {
            return "无可见范围";
        }
        if (visibility.tenantId() != null && !visibility.tenantId().isBlank()
                && !visibility.tenantId().equals(record.tenantId())) {
            return "跨租户分片";
        }
        if (!visible(visibility.bizDomains(), record.bizDomain() == null
                ? List.of() : List.of(record.bizDomain()))) {
            return "业务域不可见";
        }
        if (!visible(visibility.permissionTags(), record.permissionTags())) {
            return "权限标签不匹配";
        }
        if (!visible(visibility.aclGroups(), record.aclGroups())) {
            return "授权组不匹配";
        }
        return null;
    }

    /**
     * 可见性判定：可见集合为空时不做该维度的限制（与前置过滤语义一致）。
     */
    private static boolean visible(Set<String> visible, Collection<String> actual) {
        if (visible == null || visible.isEmpty()) {
            return true;
        }
        return actual != null && actual.stream().anyMatch(visible::contains);
    }
}
