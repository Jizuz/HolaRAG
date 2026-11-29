package com.holarag.core.reconcile;

import java.util.List;

/**
 * 对账结果。
 */
public class ReconcileResult {

    private final List<String> missing;
    private final List<String> extra;
    private final int totalAuthoritative;
    private int repaired;
    private boolean thresholdExceeded;

    public ReconcileResult(List<String> missing, List<String> extra, int totalAuthoritative) {
        this.missing = missing;
        this.extra = extra;
        this.totalAuthoritative = totalAuthoritative;
    }

    public List<String> missing() {
        return missing;
    }

    public List<String> extra() {
        return extra;
    }

    public int repaired() {
        return repaired;
    }

    public void setRepaired(int repaired) {
        this.repaired = repaired;
    }

    /**
     * 是否超过告警阈值：绝对数 &gt; 100，或比例 &gt; 0.1%。
     */
    public boolean exceededThreshold() {
        int diff = missing.size() + extra.size();
        if (diff > IndexReconcileTask.COUNT_THRESHOLD) {
            return true;
        }
        int baseline = Math.max(totalAuthoritative, diff);
        return baseline > 0 && (double) diff / baseline > IndexReconcileTask.RATIO_THRESHOLD;
    }

    public boolean thresholdExceeded() {
        return thresholdExceeded;
    }

    public void setThresholdExceeded(boolean thresholdExceeded) {
        this.thresholdExceeded = thresholdExceeded;
    }
}
