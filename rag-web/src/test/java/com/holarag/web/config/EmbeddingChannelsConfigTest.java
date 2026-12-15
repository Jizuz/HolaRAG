package com.holarag.web.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 向量通道配置与兼容垫片的测试。
 *
 * <p>三件事必须成立：
 * 1. {@code embedding.channels[]} 按顺序绑定——顺序即容灾优先级；
 * 2. 未配置新列表时按旧的 {@code dashscope.*} 合成主通道——既有部署零改动；
 * 3. 维度不一致时启动即失败——换模型即换维度，混存会静默污染索引。
 */
class EmbeddingChannelsConfigTest {

    @Test
    @DisplayName("通道列表按配置顺序绑定，顺序即优先级")
    void channelsBindInOrder() {
        Map<String, Object> source = new HashMap<>();
        source.put("embedding.channels[0].id", "dashscope");
        source.put("embedding.channels[0].base-url", "https://dashscope.aliyuncs.com/compatible-mode/v1");
        source.put("embedding.channels[0].api-key", "sk-test");
        source.put("embedding.channels[0].model", "text-embedding-v3");
        source.put("embedding.channels[0].dimension", "1024");
        source.put("embedding.channels[0].collection", "hola_rag_chunk");
        source.put("embedding.channels[1].id", "ollama");
        source.put("embedding.channels[1].base-url", "http://127.0.0.1:11434/v1");
        source.put("embedding.channels[1].model", "qwen3-embedding:0.6b");
        source.put("embedding.channels[1].dimension", "1024");
        source.put("embedding.channels[1].collection", "hola_rag_chunk_ollama");
        source.put("embedding.channels[1].require-api-key", "false");
        source.put("embedding.channels[1].timeout-millis", "3000");

        EmbeddingProperties properties = bind(source);

        assertThat(properties.getChannels()).hasSize(2);
        assertThat(properties.getChannels().get(0).getId()).isEqualTo("dashscope");
        assertThat(properties.getChannels().get(1).getId()).isEqualTo("ollama");
        assertThat(properties.getChannels().get(1).isRequireApiKey()).isFalse();
        assertThat(properties.getChannels().get(1).getTimeoutMillis()).isEqualTo(3000);
        assertThat(properties.getChannels().get(0).isRequireApiKey()).isTrue();
    }

    @Test
    @DisplayName("未配置通道列表时按 dashscope.* 合成主通道——既有部署零改动")
    void legacyConfigSynthesizesSingleChannel() {
        DashscopeProperties dashscope = new DashscopeProperties();
        dashscope.setApiKey("sk-test");
        dashscope.setEmbeddingModel("text-embedding-v3");
        dashscope.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
        dashscope.setDimension(1024);
        QdrantProperties qdrant = new QdrantProperties();
        qdrant.setCollection("hola_rag_chunk");
        qdrant.setDimension(1024);

        var channels = new RetrievalConfig().resolveChannels(new EmbeddingProperties(),
                dashscope, qdrant);

        assertThat(channels).hasSize(1);
        assertThat(channels.get(0).getId()).isEqualTo("dashscope");
        assertThat(channels.get(0).getCollection()).isEqualTo("hola_rag_chunk");
        assertThat(channels.get(0).getDimension()).isEqualTo(1024);
        assertThat(channels.get(0).isRequireApiKey()).isTrue();
    }

    @Test
    @DisplayName("兼容垫片下维度不一致时启动即失败")
    void legacyDimensionMismatchFailsFast() {
        DashscopeProperties dashscope = new DashscopeProperties();
        dashscope.setDimension(768);
        QdrantProperties qdrant = new QdrantProperties();
        qdrant.setDimension(1024);

        assertThatThrownBy(() -> new RetrievalConfig().resolveChannels(new EmbeddingProperties(),
                dashscope, qdrant))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("768")
                .hasMessageContaining("1024");
    }

    @Test
    @DisplayName("配置了通道列表时不再走兼容垫片")
    void configuredChannelsTakePrecedenceOverLegacy() {
        EmbeddingProperties properties = new EmbeddingProperties();
        EmbeddingProperties.Channel channel = new EmbeddingProperties.Channel();
        channel.setId("ollama");
        channel.setBaseUrl("http://127.0.0.1:11434/v1");
        channel.setModel("qwen3-embedding:0.6b");
        channel.setDimension(1024);
        channel.setCollection("hola_rag_chunk_ollama");
        properties.setChannels(java.util.List.of(channel));

        DashscopeProperties dashscope = new DashscopeProperties();
        dashscope.setDimension(768);
        QdrantProperties qdrant = new QdrantProperties();
        qdrant.setDimension(1024);

        var channels = new RetrievalConfig().resolveChannels(properties, dashscope, qdrant);

        assertThat(channels).hasSize(1);
        assertThat(channels.get(0).getId()).isEqualTo("ollama");
    }

    @Test
    @DisplayName("OpenAI 兼容端点由基地址拼装，末尾斜杠与重复路径都稳健")
    void endpointAssemblyIsRobust() {
        EmbeddingProperties.Channel channel = new EmbeddingProperties.Channel();
        channel.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");
        assertThat(channel.embeddingsEndpoint())
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");

        channel.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/");
        assertThat(channel.embeddingsEndpoint())
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");

        channel.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
        assertThat(channel.embeddingsEndpoint())
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
    }

    @Test
    @DisplayName("本地 Ollama 端点拼装正确（OpenAI 兼容协议）")
    void ollamaEndpointIsAssembled() {
        EmbeddingProperties.Channel channel = new EmbeddingProperties.Channel();
        channel.setBaseUrl("http://127.0.0.1:11434/v1");

        assertThat(channel.embeddingsEndpoint()).isEqualTo("http://127.0.0.1:11434/v1/embeddings");
    }

    @Test
    @DisplayName("配置缺项的通道判为不可用")
    void incompleteChannelIsNotUsable() {
        EmbeddingProperties.Channel channel = new EmbeddingProperties.Channel();
        assertThat(channel.usable()).isFalse();

        channel.setBaseUrl("http://127.0.0.1:11434/v1");
        channel.setModel("qwen3-embedding:0.6b");
        channel.setDimension(1024);
        assertThat(channel.usable()).isFalse(); // 缺 collection

        channel.setCollection("hola_rag_chunk_ollama");
        assertThat(channel.usable()).isTrue();
    }

    @Test
    @DisplayName("兼容垫片路径在维度一致时不抛异常")
    void legacyConsistentDimensionsPass() {
        DashscopeProperties dashscope = new DashscopeProperties();
        dashscope.setDimension(1024);
        QdrantProperties qdrant = new QdrantProperties();
        qdrant.setDimension(1024);

        assertThatCode(() -> new RetrievalConfig().resolveChannels(new EmbeddingProperties(),
                dashscope, qdrant)).doesNotThrowAnyException();
    }

    private static EmbeddingProperties bind(Map<String, Object> source) {
        Binder binder = new Binder(new MapConfigurationPropertySource(source));
        return binder.bind("embedding", EmbeddingProperties.class).orElseGet(EmbeddingProperties::new);
    }
}
