package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 百炼（DashScope）参数——<b>兼容垫片</b>。
 *
 * <p><b>与 mcp-servers 同名同义</b>（{@code dashscope.api-key} /
 * {@code dashscope.embedding-model} / {@code dashscope.base-url}），
 * 两个项目用同一套参数名，运维不用记两遍。
 *
 * <p><b>为什么还留着</b>：{@code embedding.channels[]} 是新的多通道配置，
 * 但既有部署的配置文件里写的是 {@code dashscope.*}。直接删掉会让升级即停机。
 * 因此：{@code embedding.channels} 为空时，用这里的值合成一个主通道
 * （collection 与维度取 {@code qdrant.*}），行为与改造前完全一致。
 *
 * <p>新配置请用 {@link EmbeddingProperties}。本类计划在 V2 移除。
 */
@ConfigurationProperties(prefix = "dashscope")
public class DashscopeProperties {

    /** 百炼 api-key。 */
    private String apiKey = "";

    /** Embedding 模型标识。 */
    private String embeddingModel = "text-embedding-v3";

    /** 百炼兼容模式基地址（OpenAI 兼容协议）。 */
    private String baseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1";

    /** 向量维度（须与 Qdrant collection 一致）。 */
    private int dimension = 1024;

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
