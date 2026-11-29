package com.holarag.web.probe;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 就绪探针：反映关键外部依赖的连通性。
 *
 * <p>关键依赖不可用时返回未就绪，实例不接收流量——避免把请求转发到
 * 「能接收但必然失败」的实例。
 */
public class ReadinessProbe {

    private static final Logger log = LoggerFactory.getLogger(ReadinessProbe.class);

    private final List<DependencyCheck> checks;

    public ReadinessProbe(List<DependencyCheck> checks) {
        this.checks = List.copyOf(checks);
    }

    /**
     * 是否就绪。
     */
    public boolean isReady() {
        return unavailableDependencies().isEmpty();
    }

    /**
     * 列出不可用的依赖。
 *
 * <p>探测抛异常视为不可用——不能因探测本身失败而误判为就绪。
     */
    public List<String> unavailableDependencies() {
        List<String> unavailable = new ArrayList<>();
        for (DependencyCheck check : checks) {
            boolean available;
            try {
                available = Boolean.TRUE.equals(check.probe().getAsBoolean());
            } catch (RuntimeException e) {
                log.warn("[Readiness] 依赖 {} 探测异常，视为不可用: {}", check.name(), e.getMessage());
                available = false;
            }
            if (!available) {
                unavailable.add(check.name());
            }
        }
        return unavailable;
    }
}
