package com.holarag.web.ingest;

import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RequestNotPermitted;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 租户维度的上传写入配额。
 *
 * <p><b>与网关限流的分工</b>（README §7.2 第 6 项）：
 * <ul>
 *   <li><b>网关</b>：按请求次数（IP / app_id）限流，Redis 计数、跨实例全局；</li>
 *   <li><b>本类</b>：按<b>租户</b>限速，护住解析流水线——
 *       租户是服务端从身份头 + {@code acl_user_group} 推导出来的，网关判定不了；
 *       且网关数不了「单次请求的成本差异」（1 个 50MB PDF 与 1 个 2KB 文本都是 1 次请求）。</li>
 * </ul>
 *
 * <p>不与网关重复计数：被网关拒掉的请求根本到不了这里，不会消耗配额。
 */
public class TenantUploadQuota {

    private static final Logger log = LoggerFactory.getLogger(TenantUploadQuota.class);

    /** 租户配额状态的条目上限：防止租户数异常膨胀导致内存增长。 */
    private static final int MAX_TRACKED_TENANTS = 10000;

    private final Map<String, RateLimiter> limiters = new ConcurrentHashMap<>();
    private final RateLimiterConfig config;

    public TenantUploadQuota(int limitForPeriod, Duration refreshPeriod) {
        this.config = RateLimiterConfig.custom()
                .limitForPeriod(limitForPeriod)
                .limitRefreshPeriod(refreshPeriod)
                // 立即拒绝而不是等待许可：RateLimiter 的默认 timeoutDuration 是 5 秒，
                // 等许可会把上传接口变成「排队拖死」——README §7.2 要求超限直接 429
                .timeoutDuration(Duration.ZERO)
                .build();
    }

    /**
     * 尝试占用一次配额。
     *
     * @param tenantId 租户
     * @return true 表示放行；false 表示超过配额
     */
    public boolean tryAcquire(String tenantId) {
        if (tenantId == null || tenantId.isBlank()) {
            // 无租户归属时不占用配额，但也不放行到业务层（那里会因租户缺失被拒）
            return false;
        }
        try {
            return limiterFor(tenantId).acquirePermission();
        } catch (RequestNotPermitted e) {
            log.warn("[TenantUploadQuota] 租户上传配额已用尽 tenantId={}", tenantId);
            return false;
        }
    }

    /**
     * 取（必要时创建）租户的限流器。
     */
    private RateLimiter limiterFor(String tenantId) {
        RateLimiter existing = limiters.get(tenantId);
        if (existing != null) {
            return existing;
        }
        if (limiters.size() >= MAX_TRACKED_TENANTS) {
            // 租户数异常膨胀时退化为按未知租户限流，不无限增长内存
            log.warn("[TenantUploadQuota] 跟踪租户数超上限，按共享配额处理 size={}", limiters.size());
            return RateLimiter.of("upload-shared", config);
        }
        return limiters.computeIfAbsent(tenantId, id -> RateLimiter.of("upload-" + id, config));
    }
}
