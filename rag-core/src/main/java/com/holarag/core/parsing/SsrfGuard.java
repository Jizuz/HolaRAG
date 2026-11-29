package com.holarag.core.parsing;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;

/**
 * 网页抓取的 SSRF 防护。
 *
 * <p><b>校验时机在「解析之后、连接之前」</b>：先解析主机名得到 IP 并校验，
 * 通过后把该 IP 直接用于连接（不重新解析），避免 DNS rebinding 在两次解析之间换地址。
 *
 * <p><b>解析全部 A 记录并逐一校验</b>：只校验第一个地址会被多 A 记录绕过
 * （首个返回公网 IP、实际连接命中内网 IP）。
 */
public class SsrfGuard implements UrlChecker {

    private static final Logger log = LoggerFactory.getLogger(SsrfGuard.class);

    /** 云厂商元数据地址（各云通用）。 */
    private static final List<String> METADATA_ADDRESSES = List.of(
            "169.254.169.254", "100.100.100.200", "fd00:ec2::254");

    private final List<String> allowedProtocols;
    private final AddressResolver addressResolver;

    public SsrfGuard(List<String> allowedProtocols) {
        this(allowedProtocols, SsrfGuard::defaultResolve);
    }

    public SsrfGuard(List<String> allowedProtocols, AddressResolver addressResolver) {
        this.allowedProtocols = allowedProtocols.stream()
                .map(p -> p.toLowerCase(Locale.ROOT))
                .toList();
        this.addressResolver = addressResolver;
    }

    /**
     * 校验目标 URL。
     *
     * @param url 目标 URL
     * @return 解析结果（含主机名与已校验的 IP），供后续直接连接
     * @throws ParseException 校验不通过
     */
    @Override
    public ResolvedTarget check(String url) {
        URI uri = parseUri(url);
        checkProtocol(uri);

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new ParseException(ParseException.Reason.REJECTED, "URL 缺少主机名: " + url);
        }

        List<InetAddress> addresses = resolve(host);
        if (addresses.isEmpty()) {
            throw new ParseException(ParseException.Reason.REJECTED,
                    "主机名无法解析: " + host);
        }
        for (InetAddress address : addresses) {
            if (isForbidden(address)) {
                log.warn("[SsrfGuard] 目标解析到受限地址 host={} ip={}，拒绝", host, address.getHostAddress());
                throw new ParseException(ParseException.Reason.REJECTED,
                        "目标地址不可访问: " + host + " → " + address.getHostAddress());
            }
        }
        // 取第一个已校验地址：后续连接直接使用它，不再重新解析（防 DNS rebinding）
        return new ResolvedTarget(host, addresses.get(0).getHostAddress(), uri);
    }

    /**
     * 校验重定向目标——每次重定向都必须重新校验。
     */
    @Override
    public ResolvedTarget checkRedirect(String url) {
        return check(url);
    }

    private URI parseUri(String url) {
        if (url == null || url.isBlank()) {
            throw new ParseException(ParseException.Reason.REJECTED, "URL 为空");
        }
        try {
            return new URI(url.trim());
        } catch (URISyntaxException e) {
            throw new ParseException(ParseException.Reason.REJECTED, "URL 格式非法: " + url, e);
        }
    }

    private void checkProtocol(URI uri) {
        String scheme = uri.getScheme();
        if (scheme == null) {
            throw new ParseException(ParseException.Reason.REJECTED, "URL 缺少协议: " + uri);
        }
        if (!allowedProtocols.contains(scheme.toLowerCase(Locale.ROOT))) {
            throw new ParseException(ParseException.Reason.REJECTED,
                    "协议不被允许: " + scheme);
        }
    }

    private List<InetAddress> resolve(String host) {
        try {
            List<InetAddress> addresses = addressResolver.resolve(host);
            return addresses == null ? List.of() : addresses;
        } catch (UnknownHostException e) {
            throw new ParseException(ParseException.Reason.REJECTED,
                    "主机名无法解析: " + host, e);
        }
    }

    /**
     * 判断地址是否受限。
     *
     * <p>覆盖：回环、任意本地地址、私有网段、链路本地、组播、任意地址、元数据地址。
     */
    private boolean isForbidden(InetAddress address) {
        String ip = address.getHostAddress();
        if (METADATA_ADDRESSES.contains(ip)) {
            return true;
        }
        return address.isAnyLocalAddress()
                || address.isLoopbackAddress()
                || address.isLinkLocalAddress()
                || address.isSiteLocalAddress()
                || address.isMulticastAddress();
    }

    private static List<InetAddress> defaultResolve(String host) throws UnknownHostException {
        return List.of(InetAddress.getAllByName(host));
    }

    /**
     * 地址解析器（抽出以便测试不依赖真实 DNS）。
     */
    @FunctionalInterface
    public interface AddressResolver {
        List<InetAddress> resolve(String host) throws UnknownHostException;
    }

}
