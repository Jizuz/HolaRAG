package com.holarag.web;

import org.slf4j.MDC;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;

import java.util.UUID;

/**
 * 应用入口。
 *
 * <p>多实例部署要求：
 * <ul>
 *   <li>每个实例生成唯一实例标识，贯穿日志 MDC 与审计记录，便于区分来源；</li>
 *   <li>停机时优雅释放资源（消费者、定时任务），不在途请求被中断。</li>
 * </ul>
 */
@SpringBootApplication(scanBasePackages = "com.holarag")
@EnableScheduling
public class HolaRagApplication {

    /** MDC 中的实例标识键。 */
    public static final String MDC_INSTANCE_ID = "instance_id";

    /** 本实例标识，全进程唯一。 */
    private static final String INSTANCE_ID = resolveInstanceId();

    public static void main(String[] args) {
        SpringApplication.run(HolaRagApplication.class, args);
    }

    /**
     * 实例标识：优先取 {@code INSTANCE_ID}（容器编排显式指定）；
     * 其次取 {@code HOSTNAME}（K8s 中即 Pod 名，可区分同宿主多实例）；
     * 但 macOS 本地开发时 HOSTNAME 常为 localhost/127.0.0.1 这类无区分度的值，此时回退为随机标识。
     */
    private static String resolveInstanceId() {
        String explicit = System.getenv("INSTANCE_ID");
        if (explicit != null && !explicit.isBlank()) {
            return explicit;
        }
        String fromProp = System.getProperty("instance.id");
        if (fromProp != null && !fromProp.isBlank()) {
            return fromProp;
        }
        String hostname = System.getenv("HOSTNAME");
        if (hostname != null && !hostname.isBlank() && !isGenericHostname(hostname)) {
            return hostname;
        }
        return UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * 判断主机名是否无区分度（本地开发环境的默认值）。
     */
    private static boolean isGenericHostname(String hostname) {
        String lower = hostname.toLowerCase();
        return lower.equals("localhost") || lower.equals("127.0.0.1") || lower.equals("::1");
    }

    public static String instanceId() {
        return INSTANCE_ID;
    }

    /**
     * 实例标识注入日志上下文。
     */
    @Configuration
    static class InstanceIdLoggingConfig {

        /**
         * 把实例标识放入 MDC，使所有日志自带来源实例。
         */
        @Bean
        MdcInstanceIdInjector mdcInstanceIdInjector() {
            return new MdcInstanceIdInjector();
        }

        /**
         * 停机时清理 MDC，避免线程池复用导致实例标识串台。
         */
        @EventListener(ContextClosedEvent.class)
        void onClosed(ContextClosedEvent event) {
            MDC.remove(MDC_INSTANCE_ID);
        }
    }
}
