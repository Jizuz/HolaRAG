package com.holarag.mq.consume;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 版本过期判定测试（TDD 红阶段）。
 *
 * <p>消息乱序到达时，旧版本事件必须被丢弃而非覆盖新内容——覆盖会导致用户看到
 * 已撤销的旧版本内容。
 */
class VersionGuardTest {

    @Test
    @DisplayName("事件版本低于权威源当前版本时判定为过期")
    void staleVersionIsExpired() {
        // Given 权威源当前版本为 5，事件版本为 3
        VersionGuard guard = new VersionGuard(() -> 5L);

        // Then 判定为过期
        assertThat(guard.isExpired(3L)).isTrue();
    }

    @Test
    @DisplayName("事件版本等于或高于权威源当前版本时判定为有效")
    void currentOrNewerVersionIsNotExpired() {
        VersionGuard guard = new VersionGuard(() -> 5L);

        assertThat(guard.isExpired(5L)).isFalse();
        assertThat(guard.isExpired(6L)).isFalse();
    }

    @Test
    @DisplayName("权威源中已删除的文档，其事件判定为过期")
    void deletedDocumentEventIsExpired() {
        VersionGuard guard = new VersionGuard(() -> (Long) null);

        assertThat(guard.isExpired(1L)).isTrue();
    }

    @Test
    @DisplayName("权威源查询异常时不判定为过期，保留消息交由重试处理")
    void sourceFailureDoesNotExpireEvent() {
        VersionGuard guard = new VersionGuard(() -> {
            throw new IllegalStateException("db unavailable");
        });

        assertThat(guard.isExpiredSafely(1L)).isFalse();
    }
}
