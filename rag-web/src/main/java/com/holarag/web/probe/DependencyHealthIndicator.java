package com.holarag.web.probe;

import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;

import java.util.function.BooleanSupplier;

/**
 * 单个依赖的存活探针贡献者。
 *
 * <p>异常时报告 DOWN —— 依赖探测失败不应让整体探针误报为 UP。
 */
public class DependencyHealthIndicator implements HealthIndicator {

    private final String name;
    private final BooleanSupplier probe;

    public DependencyHealthIndicator(String name, BooleanSupplier probe) {
        this.name = name;
        this.probe = probe;
    }

    @Override
    public Health health() {
        try {
            return Boolean.TRUE.equals(probe.getAsBoolean())
                    ? Health.up().build()
                    : Health.down().withDetail("dependency", name).build();
        } catch (RuntimeException e) {
            return Health.down()
                    .withDetail("dependency", name)
                    .withDetail("error", e.getClass().getSimpleName())
                    .build();
        }
    }
}
