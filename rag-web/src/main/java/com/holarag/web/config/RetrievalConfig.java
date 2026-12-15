package com.holarag.web.config;

import com.holarag.core.chunk.ChunkRepository;
import com.holarag.core.chunk.ChunkIndexSource;
import com.holarag.core.chunk.JdbcChunkRepository;
import com.holarag.core.keyword.EsClientAdapter;
import com.holarag.core.keyword.EsKeywordIndex;
import com.holarag.core.keyword.KeywordIndex;
import com.holarag.core.retrieval.RetrievalOperation;
import com.holarag.core.retrieval.RetrievalOrchestrator;
import com.holarag.core.retrieval.RetrievalService;
import com.holarag.core.retrieval.VisibilityFilterFactory;
import com.holarag.core.vector.QdrantVectorIndex;
import com.holarag.core.vector.SimpleVectorChannel;
import com.holarag.core.vector.VectorChannel;
import com.holarag.core.vector.VectorChannelState;
import com.holarag.core.vector.VectorChannels;
import com.holarag.core.vector.VectorIndex;
import com.holarag.core.vector.VectorIndexRebuilder;
import com.holarag.core.vector.VectorIndexRebuilders;
import com.holarag.core.vector.VectorValidator;
import com.holarag.web.audit.AuditRepository;
import com.holarag.web.audit.JdbcAuditRepository;
import com.holarag.web.audit.RetrievalAuditService;
import com.holarag.web.controller.RetrieveController;
import com.holarag.web.embedding.HttpEmbeddingProvider;
import com.holarag.web.ingest.ChunkVectorDeleter;
import com.holarag.web.ingest.ChunkVectorWriter;
import com.holarag.web.ingest.VectorChannelBackfillTask;

import com.holarag.web.ingest.VectorChannelStateRepository;
import com.holarag.web.lock.TaskLock;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.RetryRegistry;

import org.apache.http.impl.client.HttpClients;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 检索链路装配：向量索引、关键词索引、过滤条件、回表、审计与接口。
 *
 * <p><b>过滤条件只有一个构造点</b>（{@link VisibilityFilterFactory}）：
 * 两路召回共用同一份 Map，从结构上杜绝「一路漏过滤」。
 *
 * <p><b>向量通路是多通道的</b>：每个通道 = 一个 Embedding 模型 + 与其向量空间匹配的
 * Qdrant collection。通道按配置顺序组成容灾链，查询侧逐个尝试，
 * 入库侧逐个写入（详见 {@link VectorChannel}）。
 */
@Configuration
@EnableConfigurationProperties({RetrievalProperties.class, QdrantProperties.class,
        EmbeddingProperties.class, DashscopeProperties.class})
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
     * 向量合法性校验器。
     */
    @Bean
    public VectorValidator vectorValidator() {
        return new VectorValidator();
    }

    /**
     * 向量通道（容灾链）。
     *
     * <p><b>启动期就核对集合的实际维度</b>：维度不符意味着两种模型的空间被混在一起，
     * 运行期表现为「召回莫名变差」而非报错——这类故障必须在启动期就暴露。
     */
    @Bean
    public VectorChannels vectorChannels(EmbeddingProperties embeddingProperties,
                                          DashscopeProperties dashscopeProperties,
                                          QdrantProperties qdrantProperties,
                                          CircuitBreakerRegistry circuitBreakers,
                                          RetryRegistry retries) {
        List<EmbeddingProperties.Channel> configs =
                resolveChannels(embeddingProperties, dashscopeProperties, qdrantProperties);
        List<EmbeddingProperties.Channel> enabled = new ArrayList<>();
        for (EmbeddingProperties.Channel config : configs) {
            if (config.isEnabled()) {
                if (!config.usable()) {
                    throw new IllegalStateException("向量通道配置不完整: id=" + config.getId()
                            + "（需要 base-url / model / dimension / collection 四项）");
                }
                enabled.add(config);
            } else {
                log.info("[RetrievalConfig] 向量通道已禁用，跳过 id={}", config.getId());
            }
        }
        if (enabled.isEmpty()) {
            throw new IllegalStateException("没有启用的向量通道：向量通路无法工作");
        }

        List<VectorChannel> channels = new ArrayList<>();
        for (int i = 0; i < enabled.size(); i++) {
            boolean primary = i == 0;
            VectorChannel channel = buildChannel(enabled.get(i), primary, qdrantProperties,
                    circuitBreakers, retries);
            if (channel != null) {
                channels.add(channel);
            }
        }
        if (channels.isEmpty()) {
            throw new IllegalStateException("没有可用的向量通道：向量通路无法工作");
        }
        log.info("[RetrievalConfig] 向量通道就绪 count={} ids={}", channels.size(),
                channels.stream().map(VectorChannel::id).toList());
        return new VectorChannels(channels);
    }

    /**
     * 主通道的向量索引（保留此 bean 以兼容按类型取用索引的用法）。
     */
    @Bean
    public VectorIndex vectorIndex(VectorChannels channels) {
        return channels.asList().get(0).index();
    }

    /**
     * 通道级向量写入状态（缺口与覆盖率）。
     */
    @Bean
    public VectorChannelState vectorChannelState(JdbcTemplate jdbcTemplate) {
        return new VectorChannelStateRepository(jdbcTemplate);
    }

    /**
     * 通道级重建器集合（按通道标识取）。
     */
    @Bean
    public VectorIndexRebuilders vectorIndexRebuilders(VectorChannels channels,
                                                        ChunkIndexSource chunkIndexSource,
                                                        VectorValidator vectorValidator,
                                                        VectorChannelState channelState) {
        List<VectorIndexRebuilder> rebuilders = new ArrayList<>();
        for (VectorChannel channel : channels.asList()) {
            rebuilders.add(new VectorIndexRebuilder(chunkIndexSource, channel, vectorValidator,
                    channelState));
        }
        return new VectorIndexRebuilders(rebuilders);
    }

    /**
     * 通道级回填的定时触发（多实例互斥）。
     */
    @Bean
    public VectorChannelBackfillTask vectorChannelBackfillTask(VectorIndexRebuilders rebuilders,
                                                                TaskLock taskLock) {
        return new VectorChannelBackfillTask(rebuilders, taskLock);
    }

    /**
     * 双路召回编排（RRF 融合 + 降级矩阵 + 通道故障转移）。
     */
    @Bean
    public RetrievalOrchestrator retrievalOrchestrator(VectorChannels channels,
                                                       KeywordIndex keywordIndex) {
        return new RetrievalOrchestrator(channels.asList(), keywordIndex);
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
            VectorChannels channels,
            ChunkRepository chunkRepository,
            VectorValidator vectorValidator,
            VectorChannelState channelState) {
        return new ChunkVectorWriter(channels.asList(), chunkRepository, vectorValidator, channelState);
    }

    /**
     * 分片向量删除器（权威源已失效的分片）。
     */
    @Bean
    public ChunkVectorDeleter chunkVectorDeleter(VectorChannels channels) {
        return new ChunkVectorDeleter(channels.asList());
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

    // ------------------------------------------------------------------
    // 通道装配内部方法
    // ------------------------------------------------------------------

    /**
     * 解析生效的通道配置。
     *
     * <p>优先用 {@code embedding.channels}；未配置时按旧的 {@code dashscope.*}
     * 合成一个主通道——既有部署零改动。
     */
    List<EmbeddingProperties.Channel> resolveChannels(EmbeddingProperties embeddingProperties,
                                                      DashscopeProperties dashscopeProperties,
                                                      QdrantProperties qdrantProperties) {
        List<EmbeddingProperties.Channel> configured = embeddingProperties.getChannels();
        if (configured != null && !configured.isEmpty()) {
            return configured;
        }
        // 兼容垫片：维度不一致 → 启动即失败（换模型即换维度，必须换 collection 并重建）
        if (dashscopeProperties.getDimension() != qdrantProperties.getDimension()) {
            throw new IllegalStateException(
                    "Embedding 维度(" + dashscopeProperties.getDimension() + ")与 Qdrant collection 维度("
                            + qdrantProperties.getDimension() + ")不一致；"
                            + "更换模型即换维度，必须换 collection 并触发全量重建");
        }
        EmbeddingProperties.Channel channel = new EmbeddingProperties.Channel();
        channel.setId("dashscope");
        channel.setBaseUrl(dashscopeProperties.getBaseUrl());
        channel.setApiKey(dashscopeProperties.getApiKey());
        channel.setRequireApiKey(true);
        channel.setModel(dashscopeProperties.getEmbeddingModel());
        channel.setDimension(qdrantProperties.getDimension());
        channel.setCollection(qdrantProperties.getCollection());
        channel.setTimeoutMillis(HttpEmbeddingProvider.DEFAULT_TIMEOUT_MILLIS);
        channel.setEnabled(true);
        return List.of(channel);
    }

    /**
     * 装配单个通道。返回 null 表示该通道不可用（已被禁用）。
     */
    private VectorChannel buildChannel(EmbeddingProperties.Channel config,
                                        boolean primary,
                                        QdrantProperties qdrantProperties,
                                        CircuitBreakerRegistry circuitBreakers,
                                        RetryRegistry retries) {
        String id = config.getId() == null || config.getId().isBlank()
                ? "channel-" + config.getModel() : config.getId();
        String breakerName = instanceName(config.getCircuitBreakerName(),
                primary ? HttpEmbeddingProvider.DEFAULT_CIRCUIT_BREAKER : "embedding" + pascal(id));
        String retryName = instanceName(config.getRetryName(),
                primary ? HttpEmbeddingProvider.DEFAULT_RETRY : "embedding" + pascal(id));
        String qdrantBreaker = instanceName(null, primary
                ? QdrantVectorIndex.DEFAULT_CIRCUIT_BREAKER : "qdrant" + pascal(id));

        QdrantVectorIndex index = new QdrantVectorIndex(qdrantProperties.getUrl(),
                config.getCollection(), HttpClients.createDefault(),
                QdrantVectorIndex.DEFAULT_TIMEOUT_MILLIS, config.getDimension(),
                circuitBreakers, qdrantBreaker);
        // 启动期核对集合用独立的、更宽的超时窗口：检索路径的 100ms 传输层超时是
        // 「宁可走备用通道」的紧超时，拿来做一次性核对会在 Qdrant 偏慢时误杀整个应用
        //（表现为「Qdrant 不可用，无法校验向量集合」→ 应用起不来）。
        QdrantVectorIndex probe = new QdrantVectorIndex(qdrantProperties.getUrl(),
                config.getCollection(), HttpClients.createDefault(),
                qdrantProperties.getProbeTimeoutMillis(), config.getDimension(),
                circuitBreakers, qdrantBreaker);
        if (!verifyCollection(config, probe, primary)) {
            return null;
        }

        HttpEmbeddingProvider provider = new HttpEmbeddingProvider(config.embeddingsEndpoint(),
                config.getModel(), config.getDimension(), config.getApiKey(),
                config.isRequireApiKey(), breakerName, retryName, circuitBreakers, retries,
                HttpClients.createDefault(), config.getTimeoutMillis());
        return new SimpleVectorChannel(id, config.getDimension(), provider, index);
    }

    /**
     * 核对集合的实际维度；必要时创建集合。
     *
     * @return true 表示该通道可用
     */
    private boolean verifyCollection(EmbeddingProperties.Channel config,
                                     QdrantVectorIndex index,
                                     boolean primary) {
        int actual;
        try {
            actual = index.actualDimension();
        } catch (RuntimeException e) {
            if (primary) {
                throw new IllegalStateException("Qdrant 不可用，无法校验向量集合 "
                        + config.getCollection() + ": " + e.getMessage(), e);
            }
            log.error("[RetrievalConfig] 备用向量通道因 Qdrant 不可用被禁用 id={} reason={}",
                    config.getId(), e.getMessage());
            return false;
        }
        if (actual < 0) {
            // 集合不存在 → 按通道维度创建
            try {
                index.ensureCollection(config.getDimension());
                log.info("[RetrievalConfig] 已创建向量集合 collection={} dimension={}",
                        config.getCollection(), config.getDimension());
                actual = config.getDimension();
            } catch (RuntimeException e) {
                // 并发启动：另一个实例可能刚好把集合建好了（Qdrant 对已存在的集合返回 409）。
                // 复核一次：维度对得上就算成功，不该因为「别人先建了」而拒绝启动。
                actual = readDimensionQuietly(index);
                if (actual != config.getDimension()) {
                    String reason = "向量集合创建失败 collection=" + config.getCollection()
                            + ": " + e.getMessage();
                    if (primary) {
                        throw new IllegalStateException(reason, e);
                    }
                    log.error("[RetrievalConfig] 备用向量通道因集合创建失败被禁用 id={} reason={}",
                            config.getId(), reason);
                    return false;
                }
            }
        }
        if (actual != config.getDimension()) {
            String message = "向量通道维度(" + config.getDimension() + ")与 Qdrant 集合 "
                    + config.getCollection() + " 的实际维度(" + actual + ")不一致；"
                    + "更换模型即换维度，必须换 collection 并触发全量重建";
            if (primary) {
                throw new IllegalStateException(message);
            }
            log.error("[RetrievalConfig] 备用向量通道维度不符被禁用 id={} reason={}",
                    config.getId(), message);
            return false;
        }
        return true;
    }

    /**
     * 读取集合实际维度；读不到（集合不存在或 Qdrant 不可达）时返回 {@code -1}。
     */
    private int readDimensionQuietly(QdrantVectorIndex index) {
        try {
            return index.actualDimension();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String instanceName(String configured, String fallback) {
        return configured == null || configured.isBlank() ? fallback : configured;
    }

    /**
     * 通道标识转「实例名后缀」：{@code ollama} → {@code Ollama}。
     */
    private static String pascal(String id) {
        if (id == null || id.isBlank()) {
            return "";
        }
        return id.substring(0, 1).toUpperCase() + id.substring(1);
    }
}
