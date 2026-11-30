package com.holarag.core.parsing;

import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.config.Registry;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.util.EntityUtils;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.impl.conn.PoolingHttpClientConnectionManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 网页抓取器：抓取 → 提取正文 → 输出 Markdown 形态正文。
 *
 * <p><b>三道硬边界</b>（README §7.1，任务 3.5）：
 * <ul>
 *   <li>响应体大小上限——超限终止，<b>不返回被截断的正文</b>
 *       （截断的正文会被当成正常内容入库，等于把攻击者的数据灌进索引）；</li>
 *   <li>整体超时上限——连接、等待连接池、读响应共用一个截止时间；</li>
 *   <li>重定向次数上限——每一跳都重新走 {@link UrlChecker} 校验。</li>
 * </ul>
 *
 * <p><b>连接固定到已校验的 IP</b>（design D10）：HTTP 客户端的 DNS 解析被替换为
 * 「只认已固定地址」的解析器——请求 URL 仍是原主机名（Host 头、TLS SNI、
 * 证书校验全部照常），但底层只会连到校验通过的那个 IP。
 * 未固定的域名<b>直接解析失败</b>，因此绕过校验的连接路径不存在。
 */
public class WebCrawler implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(WebCrawler.class);

    private static final String USER_AGENT = "hola-rag/1.0 (+https://hola.internal/bot)";

    /**
     * 抓取资源上限。
     *
     * @param maxBodyBytes 响应体字节上限
     * @param timeout      整体超时
     * @param maxRedirects 重定向次数上限
     */
    public record Limits(long maxBodyBytes, Duration timeout, int maxRedirects) {

        public Limits {
            if (maxBodyBytes <= 0) {
                throw new IllegalArgumentException("响应体上限必须为正数");
            }
            if (timeout == null || timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("超时上限必须为正数");
            }
            if (maxRedirects < 0) {
                throw new IllegalArgumentException("重定向次数不能为负");
            }
        }
    }

    private final UrlChecker urlChecker;
    private final WebContentExtractor extractor;
    private final Limits limits;
    /** 已校验主机名 → 已校验 IP。未登记的主机名解析失败（fail-closed）。 */
    private final Map<String, InetAddress> pinnedAddresses = new ConcurrentHashMap<>();
    private final CloseableHttpClient httpClient;

    public WebCrawler(UrlChecker urlChecker, WebContentExtractor extractor, Limits limits) {
        this.urlChecker = urlChecker;
        this.extractor = extractor;
        this.limits = limits;
        this.httpClient = buildClient();
    }

    /**
     * 抓取到的页面。
     *
     * @param title 页面标题（无标题时为空串）
     * @param content Markdown 形态正文
     * @param finalUrl 跟随重定向后的最终 URL
     */
    public record CrawledPage(String title, String content, String finalUrl) {
    }

    /**
     * 抓取网页并提取正文（只返回正文）。
     *
     * @param url 目标 URL
     * @return Markdown 形态正文
     * @throws ParseException 校验不通过 / 超限 / 抓取失败 / 正文为空
     */
    public String fetch(String url) {
        return fetchPage(url).content();
    }

    /**
     * 抓取网页，返回标题与正文。
     *
     * <p>标题与正文一并返回：管理面需要标题做可读标识，而正文提取已经在这一层完成，
     * 再让调用方自己取一次标题就得把原始 HTML 也带出去。
     *
     * @param url 目标 URL
     * @return 抓取结果
     * @throws ParseException 校验不通过 / 超限 / 抓取失败 / 正文为空
     */
    public CrawledPage fetchPage(String url) {
        long deadline = System.nanoTime() + limits.timeout().toNanos();
        String currentUrl = url;
        int redirects = 0;

        while (true) {
            // 首跳与每一次重定向都重新校验：首跳通过不代表后续跳转放行
            ResolvedTarget target = redirects == 0
                    ? urlChecker.check(currentUrl)
                    : urlChecker.checkRedirect(currentUrl);
            pin(target);

            HttpGet request = new HttpGet(target.uri());
            request.setHeader("User-Agent", USER_AGENT);
            request.setHeader("Accept",
                    "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.8");
            request.setConfig(requestConfig(deadline));

            try (CloseableHttpResponse response = httpClient.execute(request)) {
                int status = response.getStatusLine().getStatusCode();
                if (isRedirect(status)) {
                    String location = locationOf(response);
                    // 必须消费掉重定向响应体，否则连接归还池中时未被读净，
                    // 下一跳复用该连接会被对端重置（Connection reset）。
                    EntityUtils.consumeQuietly(response.getEntity());
                    if (location == null) {
                        throw new ParseException(ParseException.Reason.REJECTED,
                                "重定向响应缺少 Location 头");
                    }
                    if (redirects >= limits.maxRedirects()) {
                        throw new ParseException(ParseException.Reason.LIMIT_EXCEEDED,
                                "重定向次数超过上限: " + limits.maxRedirects());
                    }
                    currentUrl = resolveRedirect(currentUrl, location);
                    redirects++;
                    log.debug("[WebCrawler] 跟随重定向 url={} hop={}", currentUrl, redirects);
                    continue;
                }
                if (status < 200 || status >= 300) {
                    throw new ParseException(ParseException.Reason.PARSE_ERROR,
                            "抓取失败: HTTP " + status);
                }

                HttpEntity entity = response.getEntity();
                String contentTypeValue = contentTypeOf(response);
                checkContentType(contentTypeValue);
                String html = readBody(entity, deadline, charsetOf(contentTypeValue));

                String content = extractor.extract(html);
                if (content.isBlank()) {
                    throw new ParseException(ParseException.Reason.EMPTY_CONTENT, "网页正文为空");
                }
                return new CrawledPage(extractor.extractTitle(html), content, currentUrl);
            } catch (SocketTimeoutException e) {
                // 超时单独成原因：它不是「资源超限」，调用方需要区分「等一等」与「换个地址」
                throw new ParseException(ParseException.Reason.TIMEOUT,
                        "抓取超时: 超过 " + limits.timeout().toMillis() + "ms", e);
            } catch (IOException e) {
                throw new ParseException(ParseException.Reason.PARSE_ERROR,
                        "抓取失败: " + e.getMessage(), e);
            }
        }
    }

    /**
     * 固定当前目标主机名 → 已校验 IP。
     *
     * <p>登记后，HTTP 客户端的 DNS 解析只认这个地址；未登记的主机名解析失败，
     * 从而保证「没有经过 {@link UrlChecker} 校验的地址不可能被连上」。
     */
    private void pin(ResolvedTarget target) {
        try {
            pinnedAddresses.put(target.host(), InetAddress.getByName(target.ip()));
        } catch (UnknownHostException e) {
            throw new ParseException(ParseException.Reason.REJECTED,
                    "已校验地址无法解析: " + target.ip(), e);
        }
    }

    /**
     * 读取响应体，受大小上限与整体超时双重约束。
     */
    private String readBody(HttpEntity entity, long deadline, Charset charset) {
        if (entity == null) {
            throw new ParseException(ParseException.Reason.EMPTY_CONTENT, "响应体为空");
        }
        try (InputStream input = entity.getContent()) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            long total = 0;
            int read;
            while ((read = input.read(chunk)) != -1) {
                total += read;
                if (total > limits.maxBodyBytes()) {
                    // 超限直接终止：不返回被截断的正文
                    throw new ParseException(ParseException.Reason.LIMIT_EXCEEDED,
                            "响应体超过上限: " + limits.maxBodyBytes() + " 字节");
                }
                if (System.nanoTime() > deadline) {
                    throw new ParseException(ParseException.Reason.LIMIT_EXCEEDED,
                            "抓取超时: 超过 " + limits.timeout().toMillis() + "ms");
                }
                buffer.write(chunk, 0, read);
            }
            return buffer.toString(charset);
        } catch (SocketTimeoutException e) {
            throw new ParseException(ParseException.Reason.LIMIT_EXCEEDED,
                    "抓取超时: 超过 " + limits.timeout().toMillis() + "ms", e);
        } catch (IOException e) {
            throw new ParseException(ParseException.Reason.PARSE_ERROR,
                    "读取响应体失败: " + e.getMessage(), e);
        }
    }

    /**
     * 响应内容类型必须是文本——网页路径只处理 HTML/文本，二进制内容交给文件解析链路。
     */
    private void checkContentType(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return;
        }
        String mimeType = contentType;
        int semicolon = mimeType.indexOf(';');
        if (semicolon > 0) {
            mimeType = mimeType.substring(0, semicolon);
        }
        mimeType = mimeType.trim().toLowerCase(Locale.ROOT);
        if (mimeType.startsWith("text/")
                || mimeType.contains("html")
                || mimeType.contains("xml")
                || mimeType.contains("json")) {
            return;
        }
        throw new ParseException(ParseException.Reason.UNSUPPORTED_TYPE,
                "网页内容类型不支持: " + contentType);
    }

    private RequestConfig requestConfig(long deadline) {
        int timeout = remainingMillis(deadline);
        return RequestConfig.custom()
                // 重定向必须自己处理：内置跟随会跳过 SSRF 校验
                .setRedirectsEnabled(false)
                .setConnectTimeout(timeout)
                .setConnectionRequestTimeout(timeout)
                .setSocketTimeout(timeout)
                .build();
    }

    /**
     * 构建 HTTP 客户端：DNS 解析被替换为「只认已固定地址」的解析器。
     */
    private CloseableHttpClient buildClient() {
        Registry<ConnectionSocketFactory> registry = RegistryBuilder.<ConnectionSocketFactory>create()
                .register("http", PlainConnectionSocketFactory.getSocketFactory())
                .register("https", SSLConnectionSocketFactory.getSocketFactory())
                .build();
        PoolingHttpClientConnectionManager connectionManager =
                new PoolingHttpClientConnectionManager(registry, new PinnedDnsResolver(pinnedAddresses));
        connectionManager.setMaxTotal(20);
        connectionManager.setDefaultMaxPerRoute(10);
        return HttpClients.custom()
                .setConnectionManager(connectionManager)
                // 重定向必须自己处理：内置跟随会跳过 SSRF 校验
                .disableRedirectHandling()
                // 保留默认重试策略：连接池里的连接可能已被对端关闭（未声明 Connection: close），
                // 复用它会得到 NoHttpResponseException。GET 是幂等请求，重试一次即可换新连接。
                // 重试仍走同一固定 IP，不会绕过地址校验。
                .build();
    }

    @Override
    public void close() {
        try {
            httpClient.close();
        } catch (IOException e) {
            log.warn("[WebCrawler] 关闭 HTTP 客户端失败: {}", e.getMessage());
        }
    }

    /**
     * 固定地址解析器：只解析已登记的地址，未登记即失败（fail-closed）。
     */
    private static final class PinnedDnsResolver implements DnsResolver {

        private final Map<String, InetAddress> pinned;

        private PinnedDnsResolver(Map<String, InetAddress> pinned) {
            this.pinned = pinned;
        }

        @Override
        public InetAddress[] resolve(String host) throws UnknownHostException {
            InetAddress address = pinned.get(host);
            if (address == null) {
                throw new UnknownHostException("主机未通过地址校验，拒绝连接: " + host);
            }
            return new InetAddress[]{address};
        }
    }

    private static String locationOf(CloseableHttpResponse response) {
        Header header = response.getFirstHeader("Location");
        return header == null ? null : header.getValue();
    }

    private static String contentTypeOf(CloseableHttpResponse response) {
        Header header = response.getFirstHeader("Content-Type");
        return header == null ? null : header.getValue();
    }

    /**
     * 响应体字符集：未声明时按 UTF-8 处理（中文站点的常见情形）。
     */
    private static Charset charsetOf(String contentType) {
        if (contentType == null) {
            return StandardCharsets.UTF_8;
        }
        try {
            return Charset.forName(charsetName(contentType));
        } catch (RuntimeException e) {
            return StandardCharsets.UTF_8;
        }
    }

    private static String charsetName(String contentType) {
        int index = contentType.toLowerCase(Locale.ROOT).indexOf("charset=");
        if (index < 0) {
            throw new IllegalArgumentException("未声明字符集");
        }
        String value = contentType.substring(index + "charset=".length()).trim();
        int end = value.indexOf(';');
        if (end > 0) {
            value = value.substring(0, end).trim();
        }
        return value.replace("\"", "");
    }

    /**
     * 解析重定向地址（相对地址基于当前 URL 解析）。
     */
    private static String resolveRedirect(String base, String location) {
        try {
            return URI.create(base).resolve(location.trim()).toString();
        } catch (IllegalArgumentException e) {
            throw new ParseException(ParseException.Reason.REJECTED,
                    "重定向地址非法: " + location, e);
        }
    }

    private static boolean isRedirect(int status) {
        return status == 301 || status == 302 || status == 303 || status == 307 || status == 308;
    }

    /**
     * 剩余时间（毫秒），最小 1ms——不能给 0，否则会被当成「无限等待」。
     */
    private static int remainingMillis(long deadline) {
        long remaining = (deadline - System.nanoTime()) / 1_000_000L;
        return (int) Math.max(1, Math.min(remaining, Integer.MAX_VALUE));
    }
}
