package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

/**
 * 向量通路的多通道配置（{@code embedding.channels[]}）。
 *
 * <p><b>一个「通道」= 一个 Embedding 模型 + 与其向量空间严格匹配的一个 Qdrant collection。</b>
 * 通道按列表顺序组成容灾链：前一通道不可用时自动切到下一通道。
 *
 * <p><b>为什么必须一模型一 collection</b>：不同模型的向量空间不可比，
 * 即使维度相同（百炼 {@code text-embedding-v3} 与本地 {@code qwen3-embedding} 都是 1024 维），
 * 用 A 模型的向量查 B 模型的 collection 也<b>不会报错</b>，
 * 只会让召回静默变差——表现为「搜得到但完全不相关」，比直接失败更难排查。
 *
 * <p><b>兼容</b>：未配置 {@code embedding.channels} 时，由 {@link DashscopeProperties}
 * 按旧配置合成一个主通道，既有部署零改动。
 */
@ConfigurationProperties(prefix = "embedding")
public class EmbeddingProperties {

    /** 向量通道列表，<b>顺序即优先级</b>。 */
    private List<Channel> channels = new ArrayList<>();

    public List<Channel> getChannels() {
        return channels;
    }

    public void setChannels(List<Channel> channels) {
        this.channels = channels == null ? new ArrayList<>() : channels;
    }

    /**
     * 单个向量通道的配置。
     */
    public static class Channel {

        /** 通道标识（出现在日志、指标、审计与响应的 {@code vector_source} 中）。 */
        private String id = "";

        /** Embedding 服务基地址（OpenAI 兼容协议）。 */
        private String baseUrl = "";

        /** 凭证。 */
        private String apiKey = "";

        /**
         * 是否要求凭证。
         *
         * <p>为 true 时无凭证<b>不发请求</b>（既有规则：无鉴权请求既会被服务端拒绝，
         * 也可能把查询词发到不该去的地方）；为 false 时允许空凭证且不发送 {@code Authorization} 头
         * ——本地 Ollama 这类无鉴权服务需要它。
         */
        private boolean requireApiKey = true;

        /** 模型标识。 */
        private String model = "";

        /** 向量维度（须与 {@link #collection} 指向的 collection 一致）。 */
        private int dimension = 0;

        /** 本通道向量所在的 collection。 */
        private String collection = "";

        /** 单次调用超时（毫秒）。 */
        private int timeoutMillis = 150;

        /** 是否启用。 */
        private boolean enabled = true;

        /** 熔断实例名（留空则按通道顺序推导：首个通道沿用 {@code embedding}）。 */
        private String circuitBreakerName = "";

        /** 重试实例名（留空则按通道顺序推导）。 */
        private String retryName = "";

        /**
         * Embedding 端点：基地址 + {@code /embeddings}。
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

        /** 通道是否可用（配置完整且已启用）。 */
        public boolean usable() {
            return enabled
                    && baseUrl != null && !baseUrl.isBlank()
                    && model != null && !model.isBlank()
                    && collection != null && !collection.isBlank()
                    && dimension > 0;
        }

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }

        public String getApiKey() {
            return apiKey;
        }

        public void setApiKey(String apiKey) {
            this.apiKey = apiKey;
        }

        public boolean isRequireApiKey() {
            return requireApiKey;
        }

        public void setRequireApiKey(boolean requireApiKey) {
            this.requireApiKey = requireApiKey;
        }

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getDimension() {
            return dimension;
        }

        public void setDimension(int dimension) {
            this.dimension = dimension;
        }

        public String getCollection() {
            return collection;
        }

        public void setCollection(String collection) {
            this.collection = collection;
        }

        public int getTimeoutMillis() {
            return timeoutMillis;
        }

        public void setTimeoutMillis(int timeoutMillis) {
            this.timeoutMillis = timeoutMillis;
        }

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCircuitBreakerName() {
            return circuitBreakerName;
        }

        public void setCircuitBreakerName(String circuitBreakerName) {
            this.circuitBreakerName = circuitBreakerName;
        }

        public String getRetryName() {
            return retryName;
        }

        public void setRetryName(String retryName) {
            this.retryName = retryName;
        }
    }
}
