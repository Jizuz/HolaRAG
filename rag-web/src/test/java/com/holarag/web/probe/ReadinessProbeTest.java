package com.holarag.web.probe;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 探针语义测试（TDD 红阶段）。
 *
 * <p>存活探针只反映进程状态；就绪探针反映关键依赖连通性。两者混淆会导致
 * 依赖抖动时 Pod 被反复重启（雪崩）或带病实例继续接收流量。
 */
class ReadinessProbeTest {

    @Test
    @DisplayName("关键依赖不可用时判定为未就绪")
    void unavailableDependencyMeansNotReady() {
        ReadinessProbe probe = new ReadinessProbe(List.of(
                new DependencyCheck("mysql", () -> false),
                new DependencyCheck("qdrant", () -> true)));

        assertThat(probe.isReady()).isFalse();
        assertThat(probe.unavailableDependencies()).containsExactly("mysql");
    }

    @Test
    @DisplayName("全部依赖可用时判定为就绪")
    void allDependenciesAvailableMeansReady() {
        ReadinessProbe probe = new ReadinessProbe(List.of(
                new DependencyCheck("mysql", () -> true),
                new DependencyCheck("elasticsearch", () -> true)));

        assertThat(probe.isReady()).isTrue();
        assertThat(probe.unavailableDependencies()).isEmpty();
    }

    @Test
    @DisplayName("依赖探测抛异常时判定为不可用，不因异常误判为就绪")
    void throwingDependencyMeansUnavailable() {
        ReadinessProbe probe = new ReadinessProbe(List.of(
                new DependencyCheck("elasticsearch", () -> {
                    throw new IllegalStateException("connect refused");
                })));

        assertThat(probe.isReady()).isFalse();
        assertThat(probe.unavailableDependencies()).containsExactly("elasticsearch");
    }

    @Test
    @DisplayName("存活探针不受外部依赖影响")
    void livenessIsIndependentOfDependencies() {
        LivenessProbe liveness = new LivenessProbe();

        assertThat(liveness.isAlive()).isTrue();
    }
}
