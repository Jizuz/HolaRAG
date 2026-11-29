package com.holarag.web.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Embedding 与 Qdrant 维度一致性校验（启动即失败）。
 *
 * <p>维度不一致时，Qdrant 会拒绝每一次向量写入 → 索引消息无限重投（毒消息循环），
 * 表现为「文档一直不变成 ACTIVE」且日志刷满。启动即失败比运行期反复失败好排查得多。
 */
class RetrievalConfigDimensionTest {

    @Test
    @DisplayName("维度一致时正常装配")
    void consistentDimensionsPass() {
        assertThatCode(() -> new RetrievalConfig().embeddingProvider(
                properties(1024), qdrant(1024))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("维度不一致时启动即失败")
    void mismatchedDimensionsFailFast() {
        assertThatThrownBy(() -> new RetrievalConfig().embeddingProvider(
                properties(768), qdrant(1024)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("768")
                .hasMessageContaining("1024");
    }

    @Test
    @DisplayName("兼容模式端点由基地址拼装")
    void embeddingsEndpointIsDerivedFromBaseUrl() {
        EmbeddingProperties properties = properties(1024);
        properties.setBaseUrl("https://dashscope.aliyuncs.com/compatible-mode/v1");

        assertThat(properties.embeddingsEndpoint())
                .isEqualTo("https://dashscope.aliyuncs.com/compatible-mode/v1/embeddings");
    }

    @Test
    @DisplayName("基地址末尾斜杠与重复路径都能正确拼装")
    void endpointAssemblyIsRobust() {
        EmbeddingProperties properties = properties(1024);
        properties.setBaseUrl("https://example.com/compatible-mode/v1/");

        assertThat(properties.embeddingsEndpoint())
                .isEqualTo("https://example.com/compatible-mode/v1/embeddings");

        properties.setBaseUrl("https://example.com/compatible-mode/v1/embeddings");
        assertThat(properties.embeddingsEndpoint())
                .isEqualTo("https://example.com/compatible-mode/v1/embeddings");
    }

    private static EmbeddingProperties properties(int dimension) {
        EmbeddingProperties properties = new EmbeddingProperties();
        properties.setDimension(dimension);
        properties.setApiKey("sk-test");
        return properties;
    }

    private static QdrantProperties qdrant(int dimension) {
        QdrantProperties properties = new QdrantProperties();
        properties.setDimension(dimension);
        return properties;
    }
}
