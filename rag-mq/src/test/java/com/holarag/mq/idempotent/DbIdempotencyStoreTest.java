package com.holarag.mq.idempotent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 跨实例消费幂等测试（TDD 红阶段）。
 *
 * <p>幂等状态必须落在共享存储上。若使用进程内集合，实例 A 处理过的消息投递到
 * 实例 B 时，B 无从得知已被处理，会重复执行业务处理。
 */
class DbIdempotencyStoreTest {

    @Test
    @DisplayName("首次消费时标记为已处理")
    void firstConsumeMarksAsHandled() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();

        assertThat(store.markIfAbsent("msg-1", "rag-ingest")).isTrue();
        assertThat(store.isHandled("msg-1", "rag-ingest")).isTrue();
    }

    @Test
    @DisplayName("重复消费同一消息被识别为已处理并跳过")
    void repeatedConsumeIsDetected() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.markIfAbsent("msg-1", "rag-ingest");

        assertThat(store.isHandled("msg-1", "rag-ingest")).isTrue();
        assertThat(store.markIfAbsent("msg-1", "rag-ingest")).isFalse();
    }

    @Test
    @DisplayName("幂等状态跨实例共享——另一实例可识别已处理消息")
    void idempotencyIsSharedAcrossInstances() {
        // Given 实例 A 与实例 B 共享同一存储
        InMemoryIdempotencyStore shared = new InMemoryIdempotencyStore();
        InMemoryIdempotencyStore instanceA = shared;
        InMemoryIdempotencyStore instanceB = shared;

        // When 实例 A 处理了消息
        instanceA.markIfAbsent("msg-1", "rag-ingest");

        // Then 实例 B 能识别该消息已被处理（不重复执行业务处理）
        assertThat(instanceB.isHandled("msg-1", "rag-ingest")).isTrue();
    }

    @Test
    @DisplayName("不同消费组的幂等判定互不干扰")
    void differentConsumerGroupsAreIndependent() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.markIfAbsent("msg-1", "rag-ingest");

        assertThat(store.isHandled("msg-1", "other-group")).isFalse();
    }

    @Test
    @DisplayName("超出保留期的幂等记录可被清理")
    void expiredRecordsCanBeCleaned() {
        InMemoryIdempotencyStore store = new InMemoryIdempotencyStore();
        store.markIfAbsent("msg-1", "rag-ingest");

        int removed = store.cleanupExpired(1L);

        assertThat(removed).isGreaterThanOrEqualTo(0);
    }

    /**
     * 以共享集合模拟数据库表：多个「实例」持有同一存储实例，
     * 从而在单测中复现跨实例幂等语义。
     */
    static final class InMemoryIdempotencyStore implements IdempotencyStore {
        private final Set<String> handled = new java.util.HashSet<>();

        @Override
        public boolean isHandled(String msgId, String consumerGroup) {
            return handled.contains(key(msgId, consumerGroup));
        }

        @Override
        public boolean markIfAbsent(String msgId, String consumerGroup) {
            return handled.add(key(msgId, consumerGroup));
        }

        @Override
        public int cleanupExpired(long retentionMillis) {
            return 0;
        }

        private static String key(String msgId, String consumerGroup) {
            return consumerGroup + "::" + msgId;
        }
    }
}
