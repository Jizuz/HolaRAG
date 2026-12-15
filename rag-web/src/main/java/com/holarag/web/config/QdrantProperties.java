package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Qdrant 连接参数（检索侧）。
 */
@ConfigurationProperties(prefix = "qdrant")
public class QdrantProperties {

    /** Qdrant 服务地址。 */
    private String url = "http://127.0.0.1:6333";

    /** 分片向量所在 collection。 */
    private String collection = "hola_rag_chunk";

    /** 向量维度（须与 Embedding 模型输出一致）。 */
    private int dimension = 1024;

    /**
     * <b>启动期</b>核对集合（读维度 / 建集合）的单次调用超时（毫秒）。
     *
     * <p>与检索路径的超时分开：检索路径要的是「快」（100ms 传输层超时，
     * 慢了就走备用向量通道）；启动期核对是「一次性、宁可慢也要准」——
     * 本地 Docker 里的 Qdrant 冷启动首请求可能几百毫秒，用检索路径的
     * 紧超时会把「慢」误判成「不可用」，直接把整个应用拉不起来。
     */
    private int probeTimeoutMillis = 3000;

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getCollection() {
        return collection;
    }

    public void setCollection(String collection) {
        this.collection = collection;
    }

    public int getDimension() {
        return dimension;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }

    public int getProbeTimeoutMillis() {
        return probeTimeoutMillis;
    }

    public void setProbeTimeoutMillis(int probeTimeoutMillis) {
        this.probeTimeoutMillis = probeTimeoutMillis;
    }
}
