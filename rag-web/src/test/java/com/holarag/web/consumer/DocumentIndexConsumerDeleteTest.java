package com.holarag.web.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.keyword.EsIndexDefinition;
import com.holarag.core.keyword.EsIndexManager;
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
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 索引侧删除事件测试（TDD 红阶段，任务 5.5 / 5.6）。
 *
 * <p><b>删除前必须以权威源为准</b>：文档恢复后分片重新生效，
 * 此时一条过期的删除事件若照常执行，就会把刚恢复的内容从索引里抹掉——
 * 表现为「搜不到」而不是报错，是最难排查的一类空洞。
 */
class DocumentIndexConsumerDeleteTest {

    private static final String ES_URI =
            System.getenv().getOrDefault("ELASTICSEARCH_URIS", "http://127.0.0.1:9200");
    private static final String INDEX = "hola_rag_chunk_delete_itest";

    private static ElasticsearchClient client;
    private static boolean available;

    private final List<String> vectorDeleted = new ArrayList<>();
    private final List<String> acked = new ArrayList<>();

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
            client.indices().delete(l -> l.index(INDEX));
            client._transport().close();
        }
    }

    @Test
    @DisplayName("分片在权威源已重新生效时，删除事件不把它从索引移除")
    void reactivatedChunkIsNotRemoved() {
        DocumentIndexConsumer consumer = consumer(chunkId -> true);

        consumer.handleMessage(deleteMessage("msg-reactivated", "chunk-1"));

        assertThat(vectorDeleted).isEmpty();
        assertThat(acked).containsExactly("msg-reactivated");
    }

    @Test
    @DisplayName("分片在权威源已失效时，删除事件正常移除它")
    void invalidatedChunkIsRemoved() {
        assumeTrue(available, "ES 不可用，跳过集成测试");
        EsIndexManager manager = new EsIndexManager(client, INDEX,
                EsIndexDefinition.of("ik_max_word", "ik_smart"));
        manager.ensureIndex();

        DocumentIndexConsumer consumer = DocumentIndexConsumer.create(
                "delete-itest-group", "delete-itest-topic", 3,
                new NeverHandledIdempotencyStore(),
                null,
                message -> acked.add(message.getMessageId().toString()),
                new ObjectMapper(),
                manager,
                event -> {
                },
                vectorDeleted::add,
                chunkId -> false);

        consumer.handleMessage(deleteMessage("msg-invalidated", "chunk-2"));

        assertThat(vectorDeleted).containsExactly("chunk-2");
        assertThat(acked).containsExactly("msg-invalidated");
    }

    private DocumentIndexConsumer consumer(java.util.function.Predicate<String> chunkIsActive) {
        return DocumentIndexConsumer.create(
                "delete-itest-group", "delete-itest-topic", 3,
                new NeverHandledIdempotencyStore(),
                null,
                message -> acked.add(message.getMessageId().toString()),
                new ObjectMapper(),
                offlineIndexManager(),
                event -> {
                },
                vectorDeleted::add,
                chunkId -> chunkIsActive.test(chunkId));
    }

    /**
     * 指向不可达地址的索引管理器：被跳过时根本不会用到它，
     * 若实现有误则会因连不上而暴露（消息不被确认）。
     */
    private EsIndexManager offlineIndexManager() {
        try {
            RestClient restClient = RestClient.builder(
                    HttpHost.create("http://127.0.0.1:9299")).build();
            ElasticsearchClient offline = new ElasticsearchClient(
                    new RestClientTransport(restClient, new JacksonJsonpMapper()));
            return new EsIndexManager(offline, "never_used_index",
                    EsIndexDefinition.of("ik_max_word", "ik_smart"));
        } catch (RuntimeException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MessageView deleteMessage(String msgId, String chunkId) {
        return new StubMessage(msgId, "DELETE",
                "{\"chunkId\":\"" + chunkId + "\",\"docId\":\"doc-1\",\"version\":2}");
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

    /** MessageView 替身（带标签）。 */
    static final class StubMessage implements MessageView {
        private final String msgId;
        private final String tag;
        private final String body;

        StubMessage(String msgId, String tag, String body) {
            this.msgId = msgId;
            this.tag = tag;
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
            return "delete-itest-topic";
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
        public Optional<String> getTag() {
            return Optional.of(tag);
        }

        @Override
        public Collection<String> getKeys() {
            return List.of(msgId);
        }

        @Override
        public Optional<String> getMessageGroup() {
            return Optional.empty();
        }

        @Override
        public Optional<String> getLiteTopic() {
            return Optional.empty();
        }

        @Override
        public Optional<Long> getDeliveryTimestamp() {
            return Optional.empty();
        }

        @Override
        public Optional<Integer> getPriority() {
            return Optional.empty();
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
