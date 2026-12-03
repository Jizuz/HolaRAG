package com.holarag.web.ingest;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.core.objectstore.LocalFileDocumentObjectStore;
import com.holarag.core.parsing.ParseException;
import com.holarag.core.parsing.WebCrawler;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessageProducer;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 网页抓取入库服务集成测试（TDD 红阶段，任务 2.3 / 2.5）。
 *
 * <p>两条关键行为：
 * <ul>
 *   <li><b>先判定后抓取</b>——业务域越权时不得发起任何网络访问
 *       （否则越权请求就多了一个「借网关探测地址可达性」的口子）；</li>
 *   <li><b>抓取并发有上界</b>——并发达上限时直接拒绝，不排队。</li>
 * </ul>
 */
class DocumentWebCrawlServiceTest {

    private static final String URL = System.getenv().getOrDefault(
            "HOLA_RAG_MYSQL_URL",
            "jdbc:mysql://127.0.0.1:3306/hola_rag?useUnicode=true&characterEncoding=utf8"
                    + "&useSSL=false&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true");
    private static final String USER = System.getenv().getOrDefault("HOLA_RAG_MYSQL_USER", "hola");
    private static final String PASSWORD =
            System.getenv().getOrDefault("HOLA_RAG_MYSQL_PASSWORD", "hola");

    private static JdbcTemplate jdbc;
    private static boolean available;

    private final List<String> createdDocIds = new ArrayList<>();
    private int docInfoBaseline;
    private int txLogBaseline;
    private Path objectRoot;
    private StubCrawler crawler;
    private DocumentWebCrawlService service;

    @BeforeAll
    static void setUpDatabase() {
        try {
            DriverManagerDataSource dataSource = new DriverManagerDataSource(URL, USER, PASSWORD);
            jdbc = new JdbcTemplate(dataSource);
            jdbc.queryForObject("SELECT 1", Integer.class);
            available = true;
        } catch (RuntimeException e) {
            available = false;
        }
    }

    @BeforeEach
    void setUp() throws IOException {
        assumeTrue(available, "MySQL 不可用，跳过集成测试");
        docInfoBaseline = docInfoCount();
        txLogBaseline = txLogCount();
        objectRoot = Files.createTempDirectory("hola-crawl-test");
        crawler = new StubCrawler();
        service = new DocumentWebCrawlService(writer(), crawler, bulkhead(4));
    }

    @AfterEach
    void cleanUp() {
        if (!available) {
            return;
        }
        for (String docId : createdDocIds) {
            jdbc.update("DELETE FROM tx_log WHERE aggregate_id = ?", docId);
            jdbc.update("DELETE FROM doc_info WHERE doc_id = ?", docId);
        }
        createdDocIds.clear();
    }

    @Test
    @DisplayName("业务域越权时拒绝，且不发起任何网络访问")
    void invisibleBizDomainDoesNotFetch() {
        assertThatThrownBy(() -> service.crawl(identity(), command("http://a/b", "secret")))
                .isInstanceOf(com.holarag.core.auth.AccessDeniedException.class);

        assertThat(crawler.calls()).isZero();
        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("抓取成功后正文以 Markdown 落对象存储并入库")
    void crawlStoresContentAndMetadata() throws IOException {
        crawler.page = new WebCrawler.CrawledPage("员工手册", "# 员工手册\n正文内容", "http://a/b");

        DocumentUploadResult result = service.crawl(identity(), command("http://a/b", "hr"));
        createdDocIds.add(result.docId());

        assertThat(result.status()).isEqualTo("PENDING");
        assertThat(docInfoCount()).isEqualTo(docInfoBaseline + 1);
        Integer txLogs = jdbc.queryForObject(
                "SELECT COUNT(1) FROM tx_log WHERE aggregate_id = ?", Integer.class, result.docId());
        assertThat(txLogs).isEqualTo(1);

        String docType = jdbc.queryForObject(
                "SELECT doc_type FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        assertThat(docType).isEqualTo("markdown");

        String objectKey = jdbc.queryForObject(
                "SELECT object_key FROM doc_info WHERE doc_id = ?", String.class, result.docId());
        Path object = objectRoot.resolve(objectKey);
        assertThat(object).exists();
        assertThat(Files.readString(object)).contains("正文内容");
    }

    @Test
    @DisplayName("标题优先取请求指定值")
    void requestTitleWins() {
        crawler.page = new WebCrawler.CrawledPage("网页标题", "正文", "http://a/b");

        DocumentUploadResult result = service.crawl(identity(),
                new DocumentCrawlCommand("http://a/b", "hr", "指定标题", null,
                        List.of("tag-a"), List.of("group-a")));
        createdDocIds.add(result.docId());

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("指定标题");
    }

    @Test
    @DisplayName("未指定标题时取网页标题")
    void pageTitleUsedWhenRequestHasNone() {
        crawler.page = new WebCrawler.CrawledPage("网页标题", "正文", "http://a/b");

        DocumentUploadResult result = service.crawl(identity(), command("http://a/b", "hr"));
        createdDocIds.add(result.docId());

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isEqualTo("网页标题");
    }

    @Test
    @DisplayName("网页也没有标题时以 URL 兜底")
    void urlUsedAsTitleFallback() {
        crawler.page = new WebCrawler.CrawledPage("", "正文", "http://a/b");

        DocumentUploadResult result = service.crawl(identity(), command("http://a/b", "hr"));
        createdDocIds.add(result.docId());

        String title = jdbc.queryForObject("SELECT title FROM doc_info WHERE doc_id = ?",
                String.class, result.docId());
        assertThat(title).isNotBlank();
        assertThat(title).contains("http");
    }

    @Test
    @DisplayName("抓取失败时不产生任何数据")
    void fetchFailureLeavesNoData() {
        crawler.failure = new ParseException(ParseException.Reason.PARSE_ERROR, "模拟抓取失败");

        assertThatThrownBy(() -> service.crawl(identity(), command("http://a/b", "hr")))
                .isInstanceOf(ParseException.class);

        assertThat(docInfoCount()).isEqualTo(docInfoBaseline);
        assertThat(txLogCount()).isEqualTo(txLogBaseline);
    }

    @Test
    @DisplayName("并发抓取数达上限时新请求被拒，不排队")
    void concurrentCrawlLimitIsEnforced() {
        crawler.hold = true;
        DocumentWebCrawlService limited =
                new DocumentWebCrawlService(writer(), crawler, bulkhead(1));

        Thread holder = new Thread(() -> {
            try {
                limited.crawl(identity(), command("http://a/b", "hr"));
            } catch (RuntimeException ignored) {
                // 首个请求的结果不关心
            }
        });
        holder.start();
        awaitCrawlStarted();

        assertThatThrownBy(() -> limited.crawl(identity(), command("http://a/b", "hr")))
                .isInstanceOf(io.github.resilience4j.bulkhead.BulkheadFullException.class);

        crawler.hold = false;
    }

    private void awaitCrawlStarted() {
        long deadline = System.nanoTime() + java.time.Duration.ofSeconds(5).toNanos();
        while (crawler.calls() == 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private DocumentIngestWriter writer() {
        return new DocumentIngestWriter(
                new GatewayIdentityResolver(new StubAclRepository()),
                new StubAclRepository(),
                new LocalFileDocumentObjectStore(objectRoot),
                new DocumentMetadataRepository(jdbc),
                new TxMessageProducer(new NoopBrokerGateway(), "hola_rag_doc_change",
                        new com.fasterxml.jackson.databind.ObjectMapper()),
                null);
    }

    private Bulkhead bulkhead(int maxConcurrent) {
        return Bulkhead.of("test-web-crawl",
                BulkheadConfig.custom().maxConcurrentCalls(maxConcurrent).build());
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:read"));
    }

    private DocumentCrawlCommand command(String url, String bizDomain) {
        return new DocumentCrawlCommand(url, bizDomain, null, null,
                List.of("tag-a"), List.of("group-a"));
    }

    private int docInfoCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM doc_info", Integer.class);
        return count == null ? 0 : count;
    }

    private int txLogCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(1) FROM tx_log", Integer.class);
        return count == null ? 0 : count;
    }

    /** 抓取器替身：可控制返回值、失败与阻塞。 */
    static final class StubCrawler extends WebCrawler {

        private CrawledPage page = new CrawledPage("标题", "正文", "http://a/b");
        private RuntimeException failure;
        private final AtomicInteger calls = new AtomicInteger();
        private volatile boolean hold;

        StubCrawler() {
            super(null, null, null);
        }

        @Override
        public CrawledPage fetchPage(String url) {
            calls.incrementAndGet();
            if (hold) {
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) {
                throw failure;
            }
            return page;
        }

        @Override
        public void close() {
            // 无资源可关
        }

        int calls() {
            return calls.get();
        }
    }

    /** 授权数据替身：用户固定属于一个覆盖 hr 域的组。 */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of(new UserGroupBinding("group-a", "tenant-1"));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return Set.of("hr");
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of("tag-a");
        }
    }

    /** Broker 网关替身。 */
    static final class NoopBrokerGateway implements TxBrokerGateway {

        @Override
        public Transaction beginTransaction() {
            return null;
        }

        @Override
        public void sendHalfMessage(Message message, Transaction transaction) {
        }

        @Override
        public void commit(Transaction transaction) {
        }

        @Override
        public void rollback(Transaction transaction) {
        }
    }
}
