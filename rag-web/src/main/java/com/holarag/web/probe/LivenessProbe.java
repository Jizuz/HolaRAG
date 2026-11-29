package com.holarag.web.probe;

/**
 * 存活探针：仅反映进程状态。
 *
 * <p>刻意不检查外部依赖——依赖抖动时若存活探针失败，Pod 会被反复重启形成雪崩。
 * 依赖问题由就绪探针负责（摘流量而非重启）。
 */
public class LivenessProbe {

    /**
     * 是否存活。进程能响应即视为存活。
     */
    public boolean isAlive() {
        return true;
    }
}
