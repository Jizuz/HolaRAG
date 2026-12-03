package com.holarag.web.config;

import com.holarag.core.chunking.ChunkerRegistry;
import com.holarag.core.chunking.MarkdownStructureChunker;
import com.holarag.core.chunking.RecursiveCharacterChunker;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.core.ingest.ChunkStore;
import com.holarag.core.ingest.DocumentIngestService;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.ingest.IngestRepository;
import com.holarag.core.ingest.JdbcChunkStore;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.parsing.WebCrawler;
import com.holarag.core.parsing.DocumentParserRegistry;
import com.holarag.core.parsing.SsrfGuard;
import com.holarag.core.parsing.TikaDocumentParser;
import com.holarag.core.parsing.UploadGuard;
import com.holarag.core.parsing.WebContentExtractor;
import com.holarag.core.parsing.WebCrawler;
import com.holarag.web.ingest.ChunkIndexEventPublisher;
import com.holarag.web.ingest.DocumentChangeHandler;
import com.holarag.web.ingest.DocumentIngestDispatcher;
import com.holarag.web.ingest.DocumentIngestPipeline;
import com.holarag.web.ingest.DocumentStatusReader;
import com.holarag.web.ingest.DocumentIngestController;
import com.holarag.web.ingest.DocumentIngestWriter;
import com.holarag.web.ingest.DocumentTextIngestOperation;
import com.holarag.web.ingest.DocumentTextIngestService;
import com.holarag.web.ingest.DocumentWebCrawlOperation;
import com.holarag.web.ingest.DocumentWebCrawlService;
import com.holarag.web.ingest.DocumentUploadController;
import com.holarag.web.ingest.DocumentUploadOperation;
import com.holarag.web.ingest.TenantUploadQuota;
import com.holarag.web.lock.JdbcTaskLock;
import com.holarag.web.lock.TaskLock;
import com.holarag.web.ingest.DocumentUploadService;
import com.holarag.web.ingest.PendingCompensationScan;
import com.holarag.web.ingest.PendingCompensationScanner;
import com.holarag.web.ingest.PendingCompensationTask;
import com.holarag.web.ingest.IngestOperation;
import com.holarag.web.ingest.MetadataDocumentStatusReader;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadRegistry;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import com.holarag.mq.producer.MessageSender;
import com.holarag.mq.tx.TxMessageProducer;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 入库链路 Bean 装配：解析器、分块器、分片存储与调度器。
 */
@Configuration
@EnableConfigurationProperties(IngestProperties.class)
public class IngestConfig {

    private static final Logger log = LoggerFactory.getLogger(IngestConfig.class);

    /**
     * 解析器注册表：文件走 Tika（按内容特征识别类型，不信任扩展名）。
     */
    @Bean
    public DocumentParserRegistry documentParserRegistry() {
        return new DocumentParserRegistry(List.of(new TikaDocumentParser()));
    }

    /**
     * 分块器注册表：Markdown 走结构感知策略，其余走递归字符兜底。
     */
    @Bean
    public ChunkerRegistry chunkerRegistry() {
        return new ChunkerRegistry(List.of(new MarkdownStructureChunker()),
                new RecursiveCharacterChunker());
    }

    /**
     * 分片存储：写 {@code doc_chunk}，整批事务写入。
     */
    @Bean
    public ChunkStore chunkStore(JdbcTemplate jdbcTemplate) {
        return new JdbcChunkStore(jdbcTemplate);
    }

    /**
     * 入库状态读写。
     */
    @Bean
    public IngestRepository ingestRepository(JdbcTemplate jdbcTemplate) {
        return new IngestRepository(jdbcTemplate);
    }

    /**
     * 入库编排：解析 → 切分 → 落库，失败按权威状态语义处理。
     */
    @Bean
    public DocumentIngestService documentIngestService(DocumentParserRegistry parserRegistry,
                                                      ChunkerRegistry chunkerRegistry,
                                                      ChunkStore chunkStore,
                                                      IngestRepository ingestRepository) {
        return new DocumentIngestService(parserRegistry, chunkerRegistry, chunkStore, ingestRepository);
    }

    /**
     * 文档元信息读写（文档主表 + 事务日志，同事务）。
     */
    @Bean
    public DocumentMetadataRepository documentMetadataRepository(JdbcTemplate jdbcTemplate) {
        return new DocumentMetadataRepository(jdbcTemplate);
    }

    /**
     * 分片生命周期维护（版本失效、内容级去重判定）。
     */
    @Bean
    public ChunkLifecycleRepository chunkLifecycleRepository(JdbcTemplate jdbcTemplate) {
        return new ChunkLifecycleRepository(jdbcTemplate);
    }

    /**
     * 入库流水线：解析切分落库 → 旧版本失效 → 索引事件投递。
     */
    @Bean
    public DocumentIngestPipeline documentIngestPipeline(DocumentIngestService ingestService,
                                                         ChunkLifecycleRepository lifecycleRepository,
                                                         ChunkIndexEventPublisher indexPublisher) {
        return new DocumentIngestPipeline(ingestService, lifecycleRepository, indexPublisher);
    }

    /**
     * 解析调度器：解析任务一律投到 ingestExecutor（执行的是完整流水线）。
     */
    @Bean
    public DocumentIngestDispatcher documentIngestDispatcher(
            @Qualifier("ingestExecutor") ThreadPoolTaskExecutor ingestExecutor,
            DocumentIngestPipeline pipeline) {
        IngestOperation operation = pipeline::run;
        return new DocumentIngestDispatcher(ingestExecutor, operation);
    }

    /**
     * 文档变更事件处理器：组装解析请求并投递到入库执行器。
     */
    @Bean
    public DocumentChangeHandler documentChangeHandler(DocumentMetadataRepository metadataRepository,
                                                       DocumentObjectStore objectStore,
                                                       DocumentIngestDispatcher dispatcher,
                                                       IngestProperties properties,
                                                       ChunkIndexEventPublisher indexPublisher,
                                                       ChunkLifecycleRepository chunkLifecycleRepository) {
        return new DocumentChangeHandler(metadataRepository, objectStore, dispatcher, properties,
                indexPublisher, chunkLifecycleRepository);
    }

    /**
     * 上传编排：校验 → 落对象存储 → 写权威源 → 投递事务消息。
     */
    @Bean
    public DocumentIngestWriter documentIngestWriter(
            com.holarag.core.auth.GatewayIdentityResolver identityResolver,
            com.holarag.core.auth.AclRepository aclRepository,
            DocumentObjectStore objectStore,
            DocumentMetadataRepository metadataRepository,
            TxMessageProducer producer,
            TenantUploadQuota uploadQuota) {
        return new DocumentIngestWriter(identityResolver, aclRepository, objectStore,
                metadataRepository, producer, uploadQuota);
    }

    @Bean
    public DocumentUploadOperation documentUploadOperation(UploadGuard uploadGuard,
                                                           DocumentIngestWriter ingestWriter) {
        return new DocumentUploadService(uploadGuard, ingestWriter);
    }

    /**
     * 租户上传配额（护住解析流水线；网关负责请求次数维度的限流）。
     */
    @Bean
    public TenantUploadQuota tenantUploadQuota(IngestProperties properties) {
        return new TenantUploadQuota(properties.getUploadQuotaPerMinute(),
                java.time.Duration.ofMinutes(1));
    }

    /**
     * 定时任务互斥锁（多实例共享存储；进程内锁在多实例下无效）。
     */
    @Bean
    public TaskLock taskLock(JdbcTemplate jdbcTemplate) {
        return new JdbcTaskLock(jdbcTemplate);
    }

    /**
     * PENDING 补偿扫描（§2.5.1 第三道兜底）。
     */
    @Bean
    public PendingCompensationScan pendingCompensationScan(JdbcTemplate jdbcTemplate,
                                                                 MessageSender messageSender,
                                                                 MqProperties mqProperties,
                                                                 IngestProperties properties) {
        return new PendingCompensationScanner(jdbcTemplate, messageSender,
                mqProperties.getTopic(),
                java.time.Duration.ofMinutes(properties.getPendingScanThresholdMinutes()),
                properties.getPendingScanBatchSize());
    }

    /**
     * 补偿扫描的定时触发（多实例互斥）。
     */
    @Bean
    public PendingCompensationTask pendingCompensationTask(PendingCompensationScan scanner,
                                                           TaskLock taskLock) {
        return new PendingCompensationTask(scanner, taskLock);
    }

    /**
     * 抓取并发舱壁：抓取占用请求线程且最长可达超时上限，
     * 舱壁把并发压在配置值以内，洪峰时快速失败而不是打满 Web 容器线程池。
     *
     * <p>实例配置来自 {@code resilience4j.bulkhead.instances.webCrawl}，
     * 缺失即启动失败（fail-fast）——悄悄退回默认并发等于没有这层保护。
     */
    @Bean
    public Bulkhead webCrawlBulkhead(BulkheadRegistry registry) {
        return registry.bulkhead("webCrawl");
    }

    /**
     * 网页抓取入库。
     */
    @Bean
    public DocumentWebCrawlOperation documentWebCrawlOperation(DocumentIngestWriter ingestWriter,
                                                               WebCrawler webCrawler,
                                                               Bulkhead webCrawlBulkhead) {
        return new DocumentWebCrawlService(ingestWriter, webCrawler, webCrawlBulkhead);
    }

    /**
     * 粘贴文本入库（大小上限与文件上传一致）。
     */
    @Bean
    public DocumentTextIngestOperation documentTextIngestOperation(DocumentIngestWriter ingestWriter,
                                                                  IngestProperties properties) {
        return new DocumentTextIngestService(ingestWriter, properties.getMaxUploadBytes());
    }

    /**
     * 写入接口（网页抓取 / 粘贴文本）。
     */
    @Bean
    public DocumentIngestController documentIngestController(DocumentWebCrawlOperation crawlOperation,
                                                           DocumentTextIngestOperation textOperation) {
        return new DocumentIngestController(crawlOperation, textOperation);
    }

    /**
     * 上传接口。
     */
    @Bean
    public DocumentUploadController documentUploadController(DocumentUploadOperation uploadOperation,
                                                             DocumentStatusReader statusReader) {
        return new DocumentUploadController(uploadOperation, statusReader);
    }

    /**
     * 文档状态查询。
     */
    @Bean
    public DocumentStatusReader documentStatusReader(DocumentMetadataRepository metadataRepository) {
        return new MetadataDocumentStatusReader(metadataRepository);
    }

    /**
     * 上传校验：大小上限 + 扩展名白名单 + 内容特征（魔数）确认。
     */
    @Bean
    public UploadGuard uploadGuard(IngestProperties properties) {
        return new UploadGuard(properties.getMaxUploadBytes(), properties.getAllowedDocTypes());
    }

    /**
     * SSRF 防护：协议白名单 + 内网地址拦截。
     */
    @Bean
    public SsrfGuard ssrfGuard(IngestProperties properties) {
        return new SsrfGuard(properties.getAllowedWebProtocols());
    }

    /**
     * 网页抓取器：响应体 / 超时 / 重定向三重上限，连接固定到已校验 IP。
     */
    @Bean(destroyMethod = "close")
    public WebCrawler webCrawler(SsrfGuard ssrfGuard, IngestProperties properties) {
        WebCrawler.Limits limits = new WebCrawler.Limits(
                properties.getMaxWebBodyBytes(),
                Duration.ofMillis(properties.getWebTimeoutMillis()),
                properties.getMaxWebRedirects());
        log.info("[IngestConfig] WebCrawler limits body={} timeout={}ms redirects={}",
                properties.getMaxWebBodyBytes(), properties.getWebTimeoutMillis(),
                properties.getMaxWebRedirects());
        return new WebCrawler(ssrfGuard, new WebContentExtractor(), limits);
    }
}
