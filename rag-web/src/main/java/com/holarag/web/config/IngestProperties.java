package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 入库链路参数（解析上限、切分参数、上传与抓取边界）。
 */
@ConfigurationProperties(prefix = "rag.ingest")
public class IngestProperties {

    /** 单个分片最大长度。 */
    private int maxChunkLength = 1000;

    /** 相邻分片重叠长度。 */
    private int overlapLength = 100;

    /** 最小分片长度（不足则并入前一片）。 */
    private int minChunkLength = 50;

    /** 单文档最大页数（PDF），超出按失败处理。 */
    private int maxPages = 200;

    /** 单文档最大单元格数（Excel），超出按失败处理。 */
    private int maxCells = 50000;

    /** 单文档最大正文字节数，超出按失败处理。 */
    private int maxContentBytes = 20 * 1024 * 1024;

    /** 上传文件大小上限。 */
    private long maxUploadBytes = 50L * 1024 * 1024;

    /** 单租户每分钟上传配额（超出返回 429）。 */
    private int uploadQuotaPerMinute = 10;

    /** 补偿扫描的滞留阈值（分钟）：PENDING 超过该时长视为滞留。 */
    private int pendingScanThresholdMinutes = 10;

    /** 补偿扫描的单批处理上限。 */
    private int pendingScanBatchSize = 100;

    /** 允许的文档类型白名单。 */
    private List<String> allowedDocTypes =
            List.of("pdf", "markdown", "text", "csv", "word", "excel", "html");

    /** 网页抓取：响应体大小上限。 */
    private long maxWebBodyBytes = 5L * 1024 * 1024;

    /** 网页抓取：整体超时（毫秒）。 */
    private long webTimeoutMillis = 10_000;

    /** 网页抓取：重定向次数上限。 */
    private int maxWebRedirects = 3;

    /** 网页抓取：允许的协议。 */
    private List<String> allowedWebProtocols = List.of("http", "https");

    public int getMaxChunkLength() {
        return maxChunkLength;
    }

    public void setMaxChunkLength(int maxChunkLength) {
        this.maxChunkLength = maxChunkLength;
    }

    public int getOverlapLength() {
        return overlapLength;
    }

    public void setOverlapLength(int overlapLength) {
        this.overlapLength = overlapLength;
    }

    public int getMinChunkLength() {
        return minChunkLength;
    }

    public void setMinChunkLength(int minChunkLength) {
        this.minChunkLength = minChunkLength;
    }

    public int getMaxPages() {
        return maxPages;
    }

    public void setMaxPages(int maxPages) {
        this.maxPages = maxPages;
    }

    public int getMaxCells() {
        return maxCells;
    }

    public void setMaxCells(int maxCells) {
        this.maxCells = maxCells;
    }

    public int getMaxContentBytes() {
        return maxContentBytes;
    }

    public void setMaxContentBytes(int maxContentBytes) {
        this.maxContentBytes = maxContentBytes;
    }

    public long getMaxUploadBytes() {
        return maxUploadBytes;
    }

    public void setMaxUploadBytes(long maxUploadBytes) {
        this.maxUploadBytes = maxUploadBytes;
    }

    public int getUploadQuotaPerMinute() {
        return uploadQuotaPerMinute;
    }

    public void setUploadQuotaPerMinute(int uploadQuotaPerMinute) {
        this.uploadQuotaPerMinute = uploadQuotaPerMinute;
    }

    public int getPendingScanThresholdMinutes() {
        return pendingScanThresholdMinutes;
    }

    public void setPendingScanThresholdMinutes(int pendingScanThresholdMinutes) {
        this.pendingScanThresholdMinutes = pendingScanThresholdMinutes;
    }

    public int getPendingScanBatchSize() {
        return pendingScanBatchSize;
    }

    public void setPendingScanBatchSize(int pendingScanBatchSize) {
        this.pendingScanBatchSize = pendingScanBatchSize;
    }

    public List<String> getAllowedDocTypes() {
        return allowedDocTypes;
    }

    public void setAllowedDocTypes(List<String> allowedDocTypes) {
        this.allowedDocTypes = allowedDocTypes;
    }

    public long getMaxWebBodyBytes() {
        return maxWebBodyBytes;
    }

    public void setMaxWebBodyBytes(long maxWebBodyBytes) {
        this.maxWebBodyBytes = maxWebBodyBytes;
    }

    public long getWebTimeoutMillis() {
        return webTimeoutMillis;
    }

    public void setWebTimeoutMillis(long webTimeoutMillis) {
        this.webTimeoutMillis = webTimeoutMillis;
    }

    public int getMaxWebRedirects() {
        return maxWebRedirects;
    }

    public void setMaxWebRedirects(int maxWebRedirects) {
        this.maxWebRedirects = maxWebRedirects;
    }

    public List<String> getAllowedWebProtocols() {
        return allowedWebProtocols;
    }

    public void setAllowedWebProtocols(List<String> allowedWebProtocols) {
        this.allowedWebProtocols = allowedWebProtocols;
    }
}
