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
}
