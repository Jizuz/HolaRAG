package com.holarag.web.config;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.holarag.web.probe.DependencyCheck;
import com.holarag.web.probe.DependencyHealthIndicator;
import com.holarag.web.probe.ReadinessProbe;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 探针装配：存活仅看进程，就绪检查关键外部依赖连通性。
 *
 * <p>两者刻意分离——依赖抖动时若存活探针失败，Pod 会被反复重启形成雪崩；
 * 依赖问题应由就绪探针处理（摘流量而非重启）。
 */
@Configuration
@EnableConfigurationProperties({MqProperties.class, EsProperties.class})
public class ProbeConfig {

    private static final Logger log = LoggerFactory.getLogger(ProbeConfig.class);

    /**
     * 构建就绪探针所需的依赖检查项。
     */
    @Bean
    public List<DependencyCheck> dependencyChecks(JdbcTemplate jdbcTemplate,
                                                 ElasticsearchClient elasticsearchClient,
                                                 MqProperties mqProperties) {
        List<DependencyCheck> checks = new ArrayList<>();
        checks.add(new DependencyCheck("mysql", () -> {
            try {
                jdbcTemplate.queryForObject("SELECT 1", Integer.class);
                return true;
            } catch (RuntimeException e) {
                return false;
            }
        }));
        checks.add(new DependencyCheck("elasticsearch", () -> esPing(elasticsearchClient)));
        checks.add(new DependencyCheck("rocketmq", () -> mqPortReachable(mqProperties.getProxyEndpoint())));
        return checks;
    }

    /**
     * 就绪探针。
     */
    @Bean
    public ReadinessProbe readinessProbe(List<DependencyCheck> dependencyChecks) {
        return new ReadinessProbe(dependencyChecks);
    }

    /**
     * 把依赖检查暴露为 Actuator 健康指示器，使 /actuator/health 反映就绪状态。
     */
    @Bean
    public List<HealthIndicator> dependencyHealthIndicators(List<DependencyCheck> dependencyChecks) {
        List<HealthIndicator> indicators = new ArrayList<>();
        for (DependencyCheck check : dependencyChecks) {
            indicators.add(new DependencyHealthIndicator(check.name(), check.probe()));
        }
        return indicators;
    }

    private boolean esPing(ElasticsearchClient client) {
        try {
            return client.ping().value();
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * 探测 RocketMQ Proxy 端口是否可达（gRPC 端口用 TCP 探测即可）。
     */
    private boolean mqPortReachable(String proxyEndpoint) {
        String host = proxyEndpoint;
        int port = 8081;
        int idx = proxyEndpoint.lastIndexOf(':');
        if (idx > 0) {
            host = proxyEndpoint.substring(0, idx);
            port = Integer.parseInt(proxyEndpoint.substring(idx + 1).trim());
        }
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), 2000);
            return true;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }
}
