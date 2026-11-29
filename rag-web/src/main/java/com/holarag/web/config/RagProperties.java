package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RagProperties 相关配置。
 */
@ConfigurationProperties(prefix = "rag")
public class RagProperties {

    /** 稠密向量召回条数 */
    private int vectorTopN = 10;

    /** 关键词召回条数 */
    private int keywordTopN = 10;

    /** RRF 平滑常数 */
    private int rrfK = 60;

    /** 单字 query 是否降级为纯向量 */
    private boolean singleCharQueryDegrade = true;

    public int getVectorTopN() {
        return vectorTopN;
    }

    public void setVectorTopN(int vectorTopN) {
        this.vectorTopN = vectorTopN;
    }

    public int getKeywordTopN() {
        return keywordTopN;
    }

    public void setKeywordTopN(int keywordTopN) {
        this.keywordTopN = keywordTopN;
    }

    public int getRrfK() {
        return rrfK;
    }

    public void setRrfK(int rrfK) {
        this.rrfK = rrfK;
    }

    public boolean isSingleCharQueryDegrade() {
        return singleCharQueryDegrade;
    }

    public void setSingleCharQueryDegrade(boolean singleCharQueryDegrade) {
        this.singleCharQueryDegrade = singleCharQueryDegrade;
    }

}
