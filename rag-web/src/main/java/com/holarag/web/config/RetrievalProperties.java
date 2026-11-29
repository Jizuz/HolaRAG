package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 检索参数。
 */
@ConfigurationProperties(prefix = "retrieval")
public class RetrievalProperties {

    /** 单次检索返回条数上限（防止调用方用大 topK 拖垮召回）。 */
    private int maxTopK = 50;

    /** 默认返回条数。 */
    private int defaultTopK = 10;

    /** 是否写入检索审计。 */
    private boolean auditEnabled = true;

    /** 检索全链路时间预算（毫秒）。 */
    private int budgetMillis = 800;

    /** 查询词长度上限。 */
    private int maxQueryLength = 512;

    /** 单次返回正文的总字符上限。 */
    private int maxTotalContentChars = 20000;

    public int getBudgetMillis() {
        return budgetMillis;
    }

    public void setBudgetMillis(int budgetMillis) {
        this.budgetMillis = budgetMillis;
    }

    public int getMaxQueryLength() {
        return maxQueryLength;
    }

    public void setMaxQueryLength(int maxQueryLength) {
        this.maxQueryLength = maxQueryLength;
    }

    public int getMaxTotalContentChars() {
        return maxTotalContentChars;
    }

    public void setMaxTotalContentChars(int maxTotalContentChars) {
        this.maxTotalContentChars = maxTotalContentChars;
    }

    public int getMaxTopK() {
        return maxTopK;
    }

    public void setMaxTopK(int maxTopK) {
        this.maxTopK = maxTopK;
    }

    public int getDefaultTopK() {
        return defaultTopK;
    }

    public void setDefaultTopK(int defaultTopK) {
        this.defaultTopK = defaultTopK;
    }

    public boolean isAuditEnabled() {
        return auditEnabled;
    }

    public void setAuditEnabled(boolean auditEnabled) {
        this.auditEnabled = auditEnabled;
    }
}
