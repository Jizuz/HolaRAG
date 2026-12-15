package com.holarag.web.audit;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.retrieval.RetrievalOutcome;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 检索审计写入。
 *
 * <p><b>审计失败不影响检索结果</b>：写审计是旁路行为，
 * 让它成为检索的可用性单点得不偿失（design D5）。
 *
 * <p><b>不落凭证明文</b>：只记录检索行为本身，不记录任何令牌或请求头原文。
 */
public class RetrievalAuditService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalAuditService.class);

    /** 查询文本落库的长度上限。 */
    private static final int MAX_QUERY_LENGTH = 500;

    private final AuditRepository auditRepository;

    public RetrievalAuditService(AuditRepository auditRepository) {
        this.auditRepository = auditRepository;
    }

    /**
     * 记录一次检索。
     *
     * @param identity  调用方身份
     * @param appId     调用方应用 ID
     * @param query     查询词
     * @param outcome   检索结果
     * @param latencyMs 耗时（毫秒）
     * @param tenantId  租户（由授权映射推导；审计表该列非空，必须给值）
     */
    public void record(GatewayIdentity identity,
                       String appId,
                       String query,
                       RetrievalOutcome outcome,
                       long latencyMs,
                       String tenantId) {
        try {
            auditRepository.save(build(identity, appId, query, outcome, latencyMs, tenantId));
        } catch (RuntimeException e) {
            // 审计是旁路：失败只记日志，不影响检索结果
            log.warn("[Audit] 检索审计写入失败，不影响检索结果: {}", e.getMessage());
        }
    }

    private AuditRecord build(GatewayIdentity identity,
                              String appId,
                              String query,
                              RetrievalOutcome outcome,
                              long latencyMs,
                              String tenantId) {
        List<AuditRecord.RejectedEntry> filtered = new ArrayList<>();
        for (var rejected : outcome.rejected()) {
            filtered.add(new AuditRecord.RejectedEntry(rejected.chunkId(), rejected.reason()));
        }
        List<String> returned = outcome.chunks().stream()
                .map(chunk -> chunk.chunkId())
                .toList();
        return new AuditRecord(
                UUID.randomUUID().toString(),
                appId == null || appId.isBlank() ? "unknown" : appId,
                identity == null ? null : identity.userId(),
                tenantId == null || tenantId.isBlank() ? "unknown" : tenantId,
                truncate(query),
                hash(query),
                outcome.vectorCandidates(),
                outcome.keywordCandidates(),
                outcome.chunks().size(),
                filtered,
                returned,
                outcome.chunks().size(),
                outcome.degraded(),
                outcome.mode() == null ? null : outcome.mode().name(),
                latencyMs,
                outcome.vectorSource());
    }

    private static String truncate(String query) {
        if (query == null) {
            return null;
        }
        return query.length() <= MAX_QUERY_LENGTH ? query : query.substring(0, MAX_QUERY_LENGTH);
    }

    private static String hash(String query) {
        if (query == null) {
            return null;
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(query.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            return null;
        }
    }
}
