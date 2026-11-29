package com.holarag.core.parsing;

import java.net.URI;

/**
 * 通过地址校验的目标。
 *
 * <p>{@code ip} 是<b>已校验</b>的地址：连接时直接使用它，不再重新解析 DNS，
 * 以消除「校验通过 → 建立连接」之间被换址（DNS rebinding）的时间差（design D10）。
 *
 * @param host 主机名（作为 Host 头与 TLS SNI 使用）
 * @param ip   已校验的 IP
 * @param uri  原始 URI（保留端口与路径）
 */
public record ResolvedTarget(String host, String ip, URI uri) {

    /**
     * 有效端口：未显式指定时按协议取默认端口。
     */
    public int port() {
        if (uri.getPort() > 0) {
            return uri.getPort();
        }
        String scheme = uri.getScheme();
        return "https".equalsIgnoreCase(scheme) ? 443 : 80;
    }

    /**
     * Host 头取值：非默认端口需带上端口号。
     */
    public String hostHeader() {
        int port = uri.getPort();
        boolean defaultPort = port <= 0
                || ("https".equalsIgnoreCase(uri.getScheme()) && port == 443)
                || ("http".equalsIgnoreCase(uri.getScheme()) && port == 80);
        return defaultPort ? host : host + ":" + port;
    }
}
