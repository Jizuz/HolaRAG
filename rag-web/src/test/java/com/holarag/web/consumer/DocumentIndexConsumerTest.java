package com.holarag.web.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.keyword.EsIndexDefinition;
import com.holarag.core.keyword.EsIndexManager;
import com.holarag.mq.consume.VersionGuard;
import com.holarag.mq.idempotent.IdempotencyStore;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import org.apache.http.HttpHost;
import org.apache.rocketmq.client.apis.message.MessageView;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 消费写索引的端到端测试（任务 4.7 与 5.4）。
 *
 * <p>两处关键行为：
 * <ul>
 *   <li><b>4.7</b>：ES 写入失败 → 消息不被确认 → 走重投，重投后两个索引最终一致；</li>
 *   <li><b>5.4</b>：多实例共享数据库幂等表 → 同一消息被多个实例收到时只处理一次。</li>
 * </ul>
 */
class DocumentIndexConsumerTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String INDEX = "hola_rag_chunk_consumer_itest";

    private static ElasticsearchClient client;
    private static boolean available;
    private static final List<String> acked = new ArrayList<>();

    @BeforeAll
    static void setUp() {
        try {
            RestClient restClient = RestClient.builder(HttpHost.create(ES_URI)).build();
            client = new ElasticsearchClient(new RestClientTransport(restClient, new JacksonJsonpMapper()));
            available = client.ping().value();
        } catch (RuntimeException | IOException e) {
            available = false;
        }
    }

    @AfterAll
    static void tearDown() throws IOException {
        if (available && client != null) {
            client.indices().delete(d -> d.index(INDEX));
            client._transport().close();
        }
    }

    @Test
    @DisplayName("ES 写入失败时不确认消息，重投后两索引最终一致")
    void esFailureDoesNotAckAndRetryEventuallyConsistent() throws IOException {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        EsIndexManager esIndexManager = new EsIndexManager(
                client, INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart"));
        esIndexManager.ensureIndex();

        AtomicInteger vectorWrites = new AtomicInteger();
        AtomicInteger failTimes = new AtomicInteger(1);

        DocumentIndexConsumer consumer = DocumentIndexConsumer.create(
                "itest-group", "itest-topic", 3,
                new NeverHandledIdempotencyStore(),
                null,
                message -> acked.add(message.getMessageId().toString()),
                new ObjectMapper(),
                esIndexManager,
                event -> {
                    vectorWrites.incrementAndGet();
                    // 首次向量写入前先让 ES 写失败，模拟 ES 不可用
                    if (failTimes.getAndDecrement() > 0) {
                        throw new IllegalStateException("模拟 ES 写入失败");
                    }
                });

        MessageView message = message("msg-fail-1", "{\"chunkId\":\"chunk-f1\",\"docId\":\"doc-f1\","
                + "\"version\":1,\"content\":\"向量检索与混合召回\",\"tenantId\":\"t1\","
                + "\"bizDomain\":\"tech\",\"permissionTags\":[\"public\"],\"aclGroups\":[\"g_rd\"]}");

        // 第一次：ES 写失败 → 不确认
        consumer.handleMessage(message);
        assertThat(acked).as("ES 写入失败时不应确认消息").isEmpty();

        // 重投：ES 写成功 → 确认
        consumer.handleMessage(message);
        assertThat(acked).containsExactly("msg-fail-1");
        assertThat(vectorWrites.get()).isEqualTo(2);

        // 最终一致：ES 索引中已有该分片
        long docs = client.count(c -> c.index(INDEX)).count();
        assertThat(docs).isEqualTo(1L);
    }

    @Test
    @DisplayName("多实例共享幂等表时，同一消息只被处理一次")
    void crossInstanceIdempotencyProcessesOnce() {
        assumeTrue(available, "ES 不可用，跳过集成测试");

        // 两个「实例」共享同一个幂等存储（生产中即同一张数据库表）
        SharedIdempotencyStore shared = new SharedIdempotencyStore();
        AtomicInteger businessCalls = new AtomicInteger();

        DocumentIndexConsumer instanceA = consumer(shared, businessCalls, "msg-shared-1");
        DocumentIndexConsumer instanceB = consumer(shared, businessCalls, "msg-shared-1");

        MessageView message = message("msg-shared-1", "{\"chunkId\":\"chunk-s1\",\"docId\":\"doc-s1\","
                + "\"version\":1,\"content\":\"共享幂等验证\",\"tenantId\":\"t1\","
                + "\"bizDomain\":\"tech\",\"permissionTags\":[\"public\"],\"aclGroups\":[\"g_rd\"]}");

        instanceA.handleMessage(message);
        instanceB.handleMessage(message);

        // 关键断言：业务只被处理一次
        assertThat(businessCalls.get()).isEqualTo(1);
    }

    private DocumentIndexConsumer consumer(SharedIdempotencyStore store,
                                           AtomicInteger businessCalls,
                                           String msgId) {
        return DocumentIndexConsumer.create(
                "itest-group", "itest-topic", 3,
                store,
                null,
                message -> acked.add(message.getMessageId().toString()),
                new ObjectMapper(),
                new EsIndexManager(client, INDEX, EsIndexDefinition.of("ik_max_word", "ik_smart")),
                event -> businessCalls.incrementAndGet());
    }

    private static MessageView message(String msgId, String body) {
        return new StubMessage(msgId, body);
    }

    /** 幂等存储：始终视为未处理。 */
    static final class NeverHandledIdempotencyStore implements IdempotencyStore {
        @Override
        public boolean isHandled(String msgId, String consumerGroup) {
            return false;
        }

        @Override
        public boolean markIfAbsent(String msgId, String consumerGroup) {
            return true;
        }

        @Override
        public int cleanupExpired(long retentionMillis) {
            return 0;
        }
    }

    /** 幂等存储：跨实例共享（模拟同一张数据库表）。 */
    static final class SharedIdempotencyStore implements IdempotencyStore {
        private final java.util.Set<String> handled = java.util.concurrent.ConcurrentHashMap.newKeySet();

        @Override
        public boolean isHandled(String msgId, String consumerGroup) {
            return handled.contains(consumerGroup + "::" + msgId);
        }

        @Override
        public boolean markIfAbsent(String msgId, String consumerGroup) {
            return handled.add(consumerGroup + "::" + msgId);
        }

        @Override
        public int cleanupExpired(long retentionMillis) {
            return 0;
        }
    }

    /** MessageView 替身。 */
    static final class StubMessage implements MessageView {
        private final String msgId;
        private final String body;

        StubMessage(String msgId, String body) {
            this.msgId = msgId;
            this.body = body;
        }

        @Override
        public org.apache.rocketmq.client.apis.message.MessageId getMessageId() {
            return new org.apache.rocketmq.client.apis.message.MessageId() {
                @Override
                public String getVersion() {
                    return "0";
                }

                @Override
                public String toString() {
                    return msgId;
                }
            };
        }

        @Override
        public String getTopic() {
            return "itest-topic";
        }

        @Override
        public ByteBuffer getBody() {
            return ByteBuffer.wrap(body.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public Map<String, String> getProperties() {
            return Map.of();
        }

        @Override
        public java.util.Optional<String> getTag() {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Collection<String> getKeys() {
            return List.of(msgId);
        }

        @Override
        public java.util.Optional<String> getMessageGroup() {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<String> getLiteTopic() {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<Long> getDeliveryTimestamp() {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<Integer> getPriority() {
            return java.util.Optional.empty();
        }

        @Override
        public String getBornHost() {
            return "127.0.0.1";
        }

        @Override
        public long getBornTimestamp() {
            return 0L;
        }

        @Override
        public int getDeliveryAttempt() {
            return 1;
        }
    }
}
