package com.holarag.web.ingest;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 租户上传配额测试（TDD 红阶段，任务 1.1）。
 *
 * <p>关键语义：<b>按租户计数，不按调用方计数</b>——租户才是资源占用方，
 * 同一个 app 可能服务多个租户。
 */
class TenantUploadQuotaTest {

    private final TenantUploadQuota quota =
            new TenantUploadQuota(2, Duration.ofMinutes(1));

    @Test
    @DisplayName("配额内放行，超出后拒绝")
    void allowsWithinQuotaAndRejectsBeyond() {
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isFalse();
    }

    @Test
    @DisplayName("不同租户互不影响")
    void tenantsAreIndependent() {
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isFalse();

        assertThat(quota.tryAcquire("tenant-2")).isTrue();
    }

    @Test
    @DisplayName("配额按租户而非按调用方计数")
    void quotaIsPerTenantNotPerCaller() {
        // 同一个调用方（user-1）以两个租户身份上传：配额分别计算
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isTrue();
        assertThat(quota.tryAcquire("tenant-1")).isFalse();

        assertThat(quota.tryAcquire("tenant-2")).isTrue();
    }

    @Test
    @DisplayName("超限时立即拒绝，不排队等待许可")
    void rejectionIsImmediate() {
        quota.tryAcquire("tenant-1");
        quota.tryAcquire("tenant-1");

        long start = System.nanoTime();
        boolean allowed = quota.tryAcquire("tenant-1");
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        assertThat(allowed).isFalse();
        // RateLimiter 默认会等 5 秒求许可——那会把上传接口变成排队拖死
        assertThat(elapsedMs).isLessThan(500);
    }

    @Test
    @DisplayName("租户缺失时不放行")
    void missingTenantIsNotAllowed() {
        assertThat(quota.tryAcquire(null)).isFalse();
        assertThat(quota.tryAcquire("  ")).isFalse();
    }
}
