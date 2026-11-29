package com.holarag.web.resilience;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import io.github.resilience4j.springboot3.bulkhead.autoconfigure.BulkheadAutoConfiguration;
import io.github.resilience4j.springboot3.circuitbreaker.autoconfigure.CircuitBreakerAutoConfiguration;
import io.github.resilience4j.springboot3.retry.autoconfigure.RetryAutoConfiguration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 依赖保护实例测试（TDD 红阶段，任务 1.2）。
 *
 * <p>本测试的价值在于验证<b>注解真的生效</b>——AOP 代理没配好时，
 * 注解会静默失效，熔断与重试形同虚设，而代码里看不出任何异常。
 *
 * <p><b>状态必须放在独立 bean 里</b>：CGLIB 代理不经构造函数，
 * 代理对象上的字段是 {@code null}——直接在代理上读写状态会得到假象。
 *
 * <p>超时不在这里验证：resilience4j 2.x 的 {@code @TimeLimiter} 只支持
 * {@code CompletionStage} 返回类型，同步方法用不了——超时改由<b>传输层</b>保证
 * （HTTP socket timeout / JDBC query timeout），用例见对应适配器测试。
 */
class DependencyResilienceTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(
                    // AOP 自动装配必须在内：否则注解不会生效，保护形同虚设
                    AopAutoConfiguration.class,
                    CircuitBreakerAutoConfiguration.class,
                    RetryAutoConfiguration.class,
                    BulkheadAutoConfiguration.class))
            .withUserConfiguration(ProtectedConfig.class)
            .withPropertyValues(
                    "resilience4j.circuitbreaker.instances.cb.sliding-window-size=4",
                    "resilience4j.circuitbreaker.instances.cb.minimum-number-of-calls=2",
                    "resilience4j.circuitbreaker.instances.cb.failure-rate-threshold=50",
                    "resilience4j.circuitbreaker.instances.cb.wait-duration-in-open-state=60s",
                    "resilience4j.retry.instances.retry.max-attempts=2",
                    "resilience4j.retry.instances.retry.wait-duration=10ms",
                    "resilience4j.retry.instances.retry.retry-exceptions=java.io.IOException",
                    "resilience4j.bulkhead.instances.ingest.max-concurrent-calls=1",
                    "resilience4j.bulkhead.instances.ingest.max-wait-duration=0s");

    @Test
    @DisplayName("可重试异常按配置重试")
    void retryableExceptionIsRetried() {
        runner.run(context -> {
            DependencyState state = context.getBean(DependencyState.class);
            state.failure = new IOException("网络抖动");

            assertThatThrownBy(() -> context.getBean(ProtectedDependency.class).call())
                    .isInstanceOf(IOException.class);

            assertThat(state.calls.get()).isEqualTo(2);
        });
    }

    @Test
    @DisplayName("不可重试异常不重试")
    void nonRetryableExceptionIsNotRetried() {
        runner.run(context -> {
            DependencyState state = context.getBean(DependencyState.class);
            state.failure = new IllegalStateException("参数错误");

            assertThatThrownBy(() -> context.getBean(ProtectedDependency.class).call())
                    .isInstanceOf(IllegalStateException.class);

            assertThat(state.calls.get()).isEqualTo(1);
        });
    }

    @Test
    @DisplayName("熔断打开后快速失败，不再调用依赖")
    void circuitBreakerFailsFastWhenOpen() {
        runner.run(context -> {
            DependencyState state = context.getBean(DependencyState.class);
            state.failure = new IllegalStateException("持续失败");
            ProtectedDependency dependency = context.getBean(ProtectedDependency.class);

            // 触发熔断：至少 minimum-number-of-calls(2) 次连续失败
            for (int i = 0; i < 4; i++) {
                try {
                    dependency.call();
                } catch (Exception ignored) {
                    // 预期失败
                }
            }
            int callsBeforeOpen = state.calls.get();

            assertThatThrownBy(dependency::call).isInstanceOf(CallNotPermittedException.class);
            // 熔断后不再进入依赖方法
            assertThat(state.calls.get()).isEqualTo(callsBeforeOpen);
        });
    }

    @Test
    @DisplayName("舱壁：并发超限时快速拒绝，而不是无限排队")
    void bulkheadRejectsWhenFull() {
        runner.run(context -> {
            DependencyState state = context.getBean(DependencyState.class);
            state.block = true;
            BulkheadDependency dependency = context.getBean(BulkheadDependency.class);

            CompletableFuture<String> first = CompletableFuture.supplyAsync(() -> {
                try {
                    return dependency.call();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            // 等第一个任务占住舱壁名额
            org.assertj.core.api.Assertions.assertThat(state.entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
                    .isTrue();

            assertThatThrownBy(dependency::call)
                    .isInstanceOf(io.github.resilience4j.bulkhead.BulkheadFullException.class);

            state.release.countDown();
            first.join();
        });
    }

    @Configuration(proxyBeanMethods = false)
    static class ProtectedConfig {

        @Bean
        DependencyState dependencyState() {
            return new DependencyState();
        }

        @Bean
        ProtectedDependency protectedDependency(DependencyState state) {
            return new ProtectedDependency(state);
        }

        @Bean
        BulkheadDependency bulkheadDependency(DependencyState state) {
            return new BulkheadDependency(state);
        }
    }

    /**
     * 带舱壁注解的依赖替身。
     */
    static class BulkheadDependency {

        private final DependencyState state;

        BulkheadDependency(DependencyState state) {
            this.state = state;
        }

        @io.github.resilience4j.bulkhead.annotation.Bulkhead(name = "ingest")
        public String call() throws Exception {
            state.entered.countDown();
            state.release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return "ok";
        }
    }

    /**
     * 依赖的可观测状态（独立 bean，不被 AOP 代理）。
     */
    static class DependencyState {
        final AtomicInteger calls = new AtomicInteger();
        volatile Exception failure;
        volatile boolean block;
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
    }

    /**
     * 带保护注解的依赖替身。
     */
    static class ProtectedDependency {

        private final DependencyState state;

        ProtectedDependency(DependencyState state) {
            this.state = state;
        }

        @CircuitBreaker(name = "cb")
        @Retry(name = "retry")
        public String call() throws Exception {
            state.calls.incrementAndGet();
            if (state.failure != null) {
                throw state.failure;
            }
            return "ok";
        }
    }
}
