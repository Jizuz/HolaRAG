package com.holarag.web.config;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.chunk.JdbcChunkRepository;
import com.holarag.core.keyword.EsClientAdapter;
import com.holarag.core.keyword.EsKeywordIndex;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.retrieval.RetrievalOperation;
import com.holarag.core.retrieval.RetrievalService;
import com.holarag.core.retrieval.VisibilityFilterFactory;
import com.holarag.core.vector.QdrantVectorIndex;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorValidator;
import com.holarag.web.audit.AuditRepository;
import com.holarag.web.audit.JdbcAuditRepository;
import com.holarag.web.audit.RetrievalAuditService;
import com.holarag.web.controller.RetrieveController;
import com.holarag.web.ingest.ChunkVectorDeleter;
import com.holarag.web.ingest.ChunkVectorWriter;
import com.holarag.web.embedding.HttpEmbeddingProvider;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 检索链路装配：向量索引、关键词索引、过滤条件、回表、审计与接口。
 *
 * <p><b>过滤条件只有一个构造点</b>（{@link VisibilityFilterFactory}）：
 * 两路召回共用同一份 Map，从结构上杜绝「一路漏过滤」。
 */
@Configuration
@EnableConfigurationProperties({RetrievalProperties.class, QdrantProperties.class,
        EmbeddingProperties.class})
public class RetrievalConfig {

    private static final Logger log = LoggerFactory.getLogger(RetrievalConfig.class);

    /**
     * 关键词召回（Elasticsearch BM25）。
     */
    @Bean
    public KeywordIndex keywordIndex(EsClientAdapter client, EsProperties properties) {
        return new EsKeywordIndex(client, properties.getIndexName());
    }

    /**
     * 稠密向量召回（Qdrant）。
     */
    @Bean
    public VectorIndex vectorIndex(QdrantProperties properties) {
        log.info("[RetrievalConfig] Qdrant 适配器就绪 url={} collection={} dimension={}",
                properties.getUrl(), properties.getCollection(), properties.getDimension());
        // 维度进适配器：查询向量在此校验（非法向量会让余弦相似度变成 NaN）
        return new QdrantVectorIndex(properties.getUrl(), properties.getCollection(),
                org.apache.http.impl.client.HttpClients.createDefault(), 100,
                properties.getDimension());
    }

    /**
     * 向量合法性校验器。
     */
    @Bean
    public VectorValidator vectorValidator() {
        return new VectorValidator();
    }

    /**
     * Embedding 调用（服务不可用即抛异常 → 向量通路降级）。
     */
    @Bean
    public RetrievalOrchestrator.QueryEmbeddingProvider embeddingProvider(
            EmbeddingProperties properties,
            QdrantProperties qdrantProperties) {
        // 维度不一致 → 每次向量写入都被 Qdrant 拒绝 → 消息无限重投（毒消息循环）。
        // 与其在运行期反复失败，不如启动即失败。
        if (properties.getDimension() != qdrantProperties.getDimension()) {
            throw new IllegalStateException(
                    "Embedding 维度(" + properties.getDimension() + ")与 Qdrant collection 维度("
                            + qdrantProperties.getDimension() + ")不一致；"
                            + "更换模型即换维度，必须换 collection 并触发全量重建");
        }
        return new HttpEmbeddingProvider(properties.embeddingsEndpoint(),
                properties.getEmbeddingModel(), properties.getDimension(),
                properties.getApiKey());
    }

    /**
     * 双路召回编排（RRF 融合 + 降级矩阵）。
     */
    @Bean
    public RetrievalOrchestrator retrievalOrchestrator(
            VectorIndex vectorIndex,
            KeywordIndex keywordIndex,
            RetrievalOrchestrator.QueryEmbeddingProvider embeddingProvider) {
        return new RetrievalOrchestrator(vectorIndex, keywordIndex, embeddingProvider);
    }

    /**
     * 过滤条件构造器（两路共用的唯一构造点）。
     */
    @Bean
    public VisibilityFilterFactory visibilityFilterFactory() {
        return new VisibilityFilterFactory();
    }

    /**
     * 分片回表。
     */
    @Bean
    public ChunkRepository chunkRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcChunkRepository(jdbcTemplate);
    }

    /**
     * 检索服务（召回 → 回表 → 校验）。
     */
    @Bean
    public RetrievalOperation retrievalOperation(RetrievalOrchestrator orchestrator,
                                               ChunkRepository chunkRepository,
                                               VisibilityFilterFactory filterFactory,
                                               RetrievalProperties properties) {
        return new RetrievalService(orchestrator, chunkRepository, filterFactory,
                properties.getBudgetMillis(), properties.getMaxQueryLength(),
                properties.getMaxTotalContentChars());
    }

    /**
     * 检索审计写入。
     */
    @Bean
    public AuditRepository auditRepository(JdbcTemplate jdbcTemplate) {
        return new JdbcAuditRepository(jdbcTemplate);
    }

    /**
     * 检索审计服务（写入失败不影响检索结果）。
     */
    @Bean
    public RetrievalAuditService retrievalAuditService(AuditRepository auditRepository) {
        return new RetrievalAuditService(auditRepository);
    }

    /**
     * 分片向量写入器（Embedding → 向量库 → 标记 vector_indexed）。
     */
    @Bean
    public ChunkVectorWriter chunkVectorWriter(
            RetrievalOrchestrator.QueryEmbeddingProvider embeddingProvider,
            VectorIndex vectorIndex,
            ChunkRepository chunkRepository,
            VectorValidator vectorValidator,
            QdrantProperties qdrantProperties) {
        return new ChunkVectorWriter(embeddingProvider, vectorIndex, chunkRepository,
                vectorValidator, qdrantProperties.getDimension());
    }

    /**
     * 分片向量删除器（权威源已失效的分片）。
     */
    @Bean
    public ChunkVectorDeleter chunkVectorDeleter(VectorIndex vectorIndex) {
        return new ChunkVectorDeleter(vectorIndex);
    }

    /**
     * 检索接口。
     */
    @Bean
    public RetrieveController retrieveController(RetrievalOperation retrievalOperation,
                                                com.holarag.core.auth.GatewayIdentityResolver identityResolver,
                                                RetrievalAuditService auditService,
                                                RetrievalProperties properties) {
        return new RetrieveController(retrievalOperation, identityResolver, auditService, properties);
    }
}
