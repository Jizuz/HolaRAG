package com.holarag.core.parsing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * SSRF 防护测试（TDD 红阶段，任务 3.3）。
 *
 * <p>核心防护点（design D10）：
 * <ul>
 *   <li>协议白名单；</li>
 *   <li>解析<b>全部</b> A 记录并逐一校验——只校验第一个会被多 A 记录绕过；</li>
 *   <li>内网 / 回环 / 链路本地 / 云元数据地址一律拒绝；</li>
 *   <li>重定向后重新校验。</li>
 * </ul>
 */
class SsrfGuardTest {

    /** 可控的地址解析器，使测试不依赖真实 DNS。 */
    @Test
    @DisplayName("非受允许协议被拒绝")
    void rejectsDisallowedProtocol() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("93.184.216.34"));

        assertThatCode(() -> guard.check("file:///etc/passwd"))
                .isInstanceOf(ParseException.class)
                .satisfies(e -> assertThat(((ParseException) e).reason())
                        .isEqualTo(ParseException.Reason.REJECTED));
    }

    @Test
    @DisplayName("内网地址被拒绝")
    void rejectsPrivateAddress() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("10.0.0.5"));

        assertThatCode(() -> guard.check("http://internal.corp/x"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("回环地址被拒绝")
    void rejectsLoopbackAddress() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("127.0.0.1"));

        assertThatCode(() -> guard.check("http://localhost/x"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("云元数据地址被拒绝")
    void rejectsCloudMetadataAddress() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("169.254.169.254"));

        assertThatCode(() -> guard.check("http://169.254.169.254/latest/meta-data/"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("链路本地地址被拒绝")
    void rejectsLinkLocalAddress() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("169.254.1.1"));

        assertThatCode(() -> guard.check("http://link.local/x"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("解析到多个地址时，逐个校验——任一为内网即拒绝")
    void rejectsWhenAnyResolvedAddressIsPrivate() {
        // 多 A 记录绕过：第一个是公网，第二个是内网
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"),
                host -> List.of(parse("93.184.216.34"), parse("10.0.0.9")));

        assertThatCode(() -> guard.check("http://mixed.example/x"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("公网地址通过校验并返回解析出的地址")
    void allowsPublicAddress() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("93.184.216.34"));

        ResolvedTarget target = guard.check("https://example.com/page");

        assertThat(target.host()).isEqualTo("example.com");
        assertThat(target.ip()).isEqualTo("93.184.216.34");
    }

    @Test
    @DisplayName("重定向目标需重新校验")
    void redirectTargetIsRechecked() {
        // 按主机名解析：evil.example 是公网，internal.corp 指向内网
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), host ->
                List.of(parse(host.startsWith("internal") ? "10.0.0.5" : "93.184.216.34")));

        // 初始地址为公网，放行
        assertThatCode(() -> guard.check("http://evil.example/redirect"))
                .doesNotThrowAnyException();

        // 重定向到内网必须被拒绝——不能因为初始地址已通过就放行
        assertThatCode(() -> guard.checkRedirect("http://internal.corp/"))
                .isInstanceOf(ParseException.class);
    }

    @Test
    @DisplayName("URL 格式非法时拒绝")
    void rejectsMalformedUrl() {
        SsrfGuard guard = new SsrfGuard(List.of("http", "https"), resolver("93.184.216.34"));

        assertThatCode(() -> guard.check("not-a-url"))
                .isInstanceOf(ParseException.class);
    }

    private static SsrfGuard.AddressResolver resolver(String ip) {
        return host -> List.of(parse(ip));
    }

    private static InetAddress parse(String ip) {
        try {
            return InetAddress.getByName(ip);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
