package com.holarag.core.parsing;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 网页抓取资源上限测试（TDD 红阶段，任务 3.5）。
 *
 * <p>抓取必须有硬边界，否则一个超大页面或一个永不返回的站点就能拖垮入库链路：
 * <ul>
 *   <li>响应体大小上限——超限终止，且<b>不返回被截断的正文</b>；</li>
 *   <li>整体超时上限——超限终止并记录超时原因；</li>
 *   <li>重定向次数上限——超限终止；</li>
 *   <li>每一次重定向都要重新走地址校验（不能因为首跳已通过就放行后续跳转）。</li>
 * </ul>
 */
class WebCrawlerTest {

    /** 响应体上限：1KB。 */
    private static final long MAX_BODY_BYTES = 1024L;

    /** 整体超时：300ms。 */
    private static final Duration TIMEOUT = Duration.ofMillis(300);

    /** 重定向次数上限：2 次。 */
    private static final int MAX_REDIRECTS = 2;

    private HttpServer server;
    private int port;
    private TestUrlChecker checker;
    private WebCrawler crawler;
    /** 服务端实际收到的 Host 头——用于验证「连固定 IP 但仍以原主机名做虚拟主机路由」。 */
    private volatile String receivedHost;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        port = server.getAddress().getPort();

        server.createContext("/ok", exchange -> {
            receivedHost = exchange.getRequestHeaders().getFirst("Host");
            respond(exchange, 200,
                    "<html><body><nav>导航栏</nav><article><h1>标题</h1><p>正文内容</p></article>"
                            + "<footer>页脚</footer></body></html>");
        });
        server.createContext("/big", exchange ->
                respond(exchange, 200, "X".repeat((int) MAX_BODY_BYTES * 4)));
        server.createContext("/slow", exchange -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            respond(exchange, 200, "迟到的正文");
        });
        server.createContext("/redirect-loop", exchange -> {
            exchange.getResponseHeaders().add("Location", "/redirect-loop");
            respond(exchange, 302, "");
        });
        server.createContext("/redirect-once", exchange -> {
            exchange.getResponseHeaders().add("Location", "/ok");
            respond(exchange, 302, "");
        });
        server.createContext("/titled", exchange ->
                respond(exchange, 200,
                        "<html><head><title>员工手册</title></head>"
                                + "<body><article><p>正文内容</p></article></body></html>"));
        server.createContext("/untitled", exchange ->
                respond(exchange, 200,
                        "<html><body><article><p>正文内容</p></article></body></html>"));
        server.createContext("/redirect-internal", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://internal.corp/secret");
            respond(exchange, 302, "");
        });
        server.setExecutor(null);
        server.start();
        checker = new TestUrlChecker();
        crawler = crawler();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
        if (crawler != null) {
            crawler.close();
        }
    }

    @Test
    @DisplayName("响应体超过上限时终止抓取，不返回被截断的正文")
    void bodyOverLimitTerminatesFetch() {
        assertThatCode(() -> crawler.fetch(url("/big")))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.LIMIT_EXCEEDED))
                .satisfies(e -> assertThat(e.getMessage()).contains("响应体"));
    }

    @Test
    @DisplayName("抓取超时终止，并记录超时原因")
    void timeoutTerminatesFetch() {
        assertThatCode(() -> crawler.fetch(url("/slow")))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.TIMEOUT))
                .satisfies(e -> assertThat(e.getMessage()).contains("超时"));
    }

    @Test
    @DisplayName("重定向次数超过上限时终止抓取")
    void redirectLimitExceededTerminatesFetch() {
        assertThatCode(() -> crawler.fetch(url("/redirect-loop")))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.LIMIT_EXCEEDED))
                .satisfies(e -> assertThat(e.getMessage()).contains("重定向"));
    }

    @Test
    @DisplayName("限额内的重定向正常跟随")
    void redirectWithinLimitIsFollowed() {
        String content = crawler.fetch(url("/redirect-once"));

        assertThat(content).contains("正文内容");
        // 首跳 + 一跳重定向 = 两次校验
        assertThat(checker.checked()).hasSize(2);
    }

    @Test
    @DisplayName("重定向目标必须重新校验——首跳通过不代表后续跳转放行")
    void redirectTargetIsRechecked() {
        checker.rejectHost("internal.corp");

        assertThatCode(() -> crawler.fetch(url("/redirect-internal")))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.REJECTED));
        // 重定向目标确实被校验过
        assertThat(checker.checked()).anyMatch(u -> u.contains("internal.corp"));
    }

    @Test
    @DisplayName("正常抓取返回正文，并剔除导航栏与页脚")
    void normalFetchExtractsMainContent() {
        String content = crawler.fetch(url("/ok"));

        assertThat(content).contains("标题").contains("正文内容");
        assertThat(content).doesNotContain("导航栏").doesNotContain("页脚");
    }

    @Test
    @DisplayName("抓取返回页面标题与正文")
    void fetchPageReturnsTitleAndContent() {
        WebCrawler.CrawledPage page = crawler.fetchPage(url("/titled"));

        assertThat(page.title()).isEqualTo("员工手册");
        assertThat(page.content()).contains("正文内容");
    }

    @Test
    @DisplayName("页面没有标题时标题为空，正文照常返回")
    void fetchPageWithoutTitleReturnsEmptyTitle() {
        WebCrawler.CrawledPage page = crawler.fetchPage(url("/untitled"));

        assertThat(page.title()).isEmpty();
        assertThat(page.content()).contains("正文内容");
    }

    @Test
    @DisplayName("既有 fetch 行为不变：只返回正文")
    void fetchStillReturnsContentOnly() {
        assertThat(crawler.fetch(url("/titled"))).contains("正文内容");
    }

    @Test
    @DisplayName("底层连接固定到已校验的 IP，但 Host 头仍用原主机名")
    void connectsToPinnedIpWithOriginalHostHeader() {
        crawler.fetch(url("/ok"));

        // 若 Host 头被写成 IP，虚拟主机路由会失败——这正是固定 IP 连接必须配 Host 头的原因
        assertThat(receivedHost).isEqualTo("test.local:" + port);
    }

    private WebCrawler crawler() {
        return new WebCrawler(checker, new WebContentExtractor(),
                new WebCrawler.Limits(MAX_BODY_BYTES, TIMEOUT, MAX_REDIRECTS));
    }

    private String url(String path) {
        return "http://test.local:" + port + path;
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "text/html; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        if (bytes.length > 0) {
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
        exchange.close();
    }

    /**
     * 测试用地址校验器：把任意主机解析到本地测试服务器（127.0.0.1），
     * 并记录每一次校验过的 URL——用于断言「重定向目标被重新校验」。
     */
    static final class TestUrlChecker implements UrlChecker {

        private final List<String> checked = new ArrayList<>();
        private String rejectHost;

        void rejectHost(String host) {
            this.rejectHost = host;
        }

        List<String> checked() {
            return checked;
        }

        @Override
        public ResolvedTarget check(String url) {
            checked.add(url);
            URI uri = URI.create(url);
            if (rejectHost != null && rejectHost.equals(uri.getHost())) {
                throw new ParseException(ParseException.Reason.REJECTED,
                        "目标地址不可访问: " + uri.getHost());
            }
            return new ResolvedTarget(uri.getHost(), "127.0.0.1", uri);
        }
    }
}
