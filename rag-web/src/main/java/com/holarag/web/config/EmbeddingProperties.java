package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 百炼（DashScope）参数。
 *
 * <p><b>与 mcp-servers 同名同义</b>（{@code dashscope.api-key} /
 * {@code dashscope.embedding-model} / {@code dashscope.base-url}），
 * 两个项目用同一套参数名，运维不用记两遍。
 *
 * <p>兼容模式（{@code compatible-mode/v1}）即 OpenAI 兼容协议，
 * 因此无需引入 langchain4j 与阿里 DashScope SDK。
 *
 * <p><b>api-key 不入库</b>：只从环境变量或配置中心注入，仓库里不出现明文。
 */
@ConfigurationProperties(prefix = "dashscope")
public class EmbeddingProperties {

    /** 百炼 api-key（无默认值，必须由环境变量/配置中心注入）。 */
    private String apiKey = "";

    /** Embedding 模型标识。 */
    private String embeddingModel = "text-embedding-v3";

    /** 百炼兼容模式基地址（OpenAI 兼容协议）。 */
    private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";

    /** 向量维度（须与 Qdrant collection 一致）。 */
    private int dimension = 1024;

    /**
     * Embedding 端点：兼容模式基地址 + {@code /embeddings}。
     */
    public String embeddingsEndpoint() {
        String base = baseUrl == null ? "" : baseUrl.trim();
        if (base.isEmpty()) {
            return "";
        }
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base.endsWith("/embeddings") ? base : base + "/embeddings";
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getEmbeddingModel() {
        return embeddingModel;
    }

    public void setEmbeddingModel(String embeddingModel) {
        this.embeddingModel = embeddingModel;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public int getDimension() {
        return dimension;
    }

    public void setDimension(int dimension) {
        this.dimension = dimension;
    }
}
