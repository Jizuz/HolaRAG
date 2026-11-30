package com.holarag.web.consumer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.keyword.EsIndexManager;
import com.holarag.core.ingest.ChunkStatusRepository;
import com.holarag.mq.consume.BaseMessageConsumer;
import com.holarag.web.ingest.ChunkDeleteEvent;
import com.holarag.web.ingest.ChunkIndexEvent;

import org.apache.rocketmq.client.apis.message.MessageView;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 文档变更事件消费者：把分片写入 ES（关键词索引）与向量库（稠密索引）。
 *
 * <p><b>写入失败不确认消息</b>（README §7.2 / 任务 4.7）：ES 或向量库写入抛异常时，
 * 异常向上传播到 {@link BaseMessageConsumer}，消息<b>不被确认</b>，待不可见时长到期后
 * 由 Broker 自动重投。这样两个索引最终一致，而不是各写一半。
 */
public class DocumentIndexConsumer extends BaseMessageConsumer {

    private static final Logger log = LoggerFactory.getLogger(DocumentIndexConsumer.class);

    /** 删除事件标签。 */
    public static final String TAG_DELETE = "DELETE";

    private DocumentIndexConsumer(String consumerGroup,
                                  String topic,
                                  int maxRetryTimes,
                                  com.holarag.mq.idempotent.IdempotencyStore idempotencyStore,
                                  com.holarag.mq.consume.VersionGuard versionGuard,
                                  Consumer<MessageView> acker,
                                  Consumer<MessageView> handler) {
        super(consumerGroup, topic, maxRetryTimes, idempotencyStore, versionGuard, acker, handler);
    }

    /**
     * 创建消费者。
     *
     * <p>用静态工厂而非构造函数直接传参：处理逻辑需要捕获 objectMapper / esIndexManager /
     * vectorWriter，而它们在 super() 调用时尚未赋值（Java 先求值 super 参数）。
     */
    public static DocumentIndexConsumer create(String consumerGroup,
                                               String topic,
                                               int maxRetryTimes,
                                               com.holarag.mq.idempotent.IdempotencyStore idempotencyStore,
                                               com.holarag.mq.consume.VersionGuard versionGuard,
                                               Consumer<MessageView> acker,
                                               ObjectMapper objectMapper,
                                               EsIndexManager esIndexManager,
                                               Consumer<ChunkIndexEvent> vectorWriter) {
        return create(consumerGroup, topic, maxRetryTimes, idempotencyStore, versionGuard,
                acker, objectMapper, esIndexManager, vectorWriter, chunkId -> {
                }, chunkId -> false);
    }

    /**
     * 创建消费者（含向量侧删除处理器）。
     *
     * <p><b>不校验权威源分片状态</b>：删除事件一律执行。
     * 生产装配请用带 {@link ChunkStatusRepository} 的重载——
     * 少了这道校验，过期的删除事件会把已恢复的分片从索引里抹掉。
     */
    public static DocumentIndexConsumer create(String consumerGroup,
                                               String topic,
                                               int maxRetryTimes,
                                               com.holarag.mq.idempotent.IdempotencyStore idempotencyStore,
                                               com.holarag.mq.consume.VersionGuard versionGuard,
                                               Consumer<MessageView> acker,
                                               ObjectMapper objectMapper,
                                               EsIndexManager esIndexManager,
                                               Consumer<ChunkIndexEvent> vectorWriter,
                                               Consumer<String> vectorDeleter) {
        return create(consumerGroup, topic, maxRetryTimes, idempotencyStore, versionGuard,
                acker, objectMapper, esIndexManager, vectorWriter, vectorDeleter, chunkId -> false);
    }

    /**
     * 创建消费者（含向量侧删除处理器与权威源分片状态校验）。
     *
     * <p><b>删除前以权威源为准</b>：分片在权威源中已重新生效（文档已恢复）时
     * 不从索引移除——否则过期的删除事件会把恢复后的内容抹掉，
     * 表现为「搜不到」而非报错。
     */
    public static DocumentIndexConsumer create(String consumerGroup,
                                               String topic,
                                               int maxRetryTimes,
                                               com.holarag.mq.idempotent.IdempotencyStore idempotencyStore,
                                               com.holarag.mq.consume.VersionGuard versionGuard,
                                               Consumer<MessageView> acker,
                                               ObjectMapper objectMapper,
                                               EsIndexManager esIndexManager,
                                               Consumer<ChunkIndexEvent> vectorWriter,
                                               Consumer<String> vectorDeleter,
                                               ChunkStatusRepository chunkStatusRepository) {
        Consumer<MessageView> handler = message -> handle(message, objectMapper, esIndexManager,
                vectorWriter, vectorDeleter, chunkStatusRepository);
        return new DocumentIndexConsumer(consumerGroup, topic, maxRetryTimes,
                idempotencyStore, versionGuard, acker, handler);
    }

    private static void handle(MessageView message,
                               ObjectMapper objectMapper,
                               EsIndexManager esIndexManager,
                               Consumer<ChunkIndexEvent> vectorWriter,
                               Consumer<String> vectorDeleter,
                               ChunkStatusRepository chunkStatusRepository) {
        // 删除事件与写入事件用标签区分，避免靠消息体猜形状
        if (message.getTag().filter(TAG_DELETE::equals).isPresent()) {
            ChunkDeleteEvent deleteEvent = parseDelete(message, objectMapper);
            // 权威源里该分片已重新生效 → 不删（文档已被恢复，删除事件已过期）
            if (chunkStatusRepository != null && chunkStatusRepository.isActive(deleteEvent.chunkId())) {
                log.info("[IndexConsumer] 分片已重新生效，跳过索引删除 chunkId={} docId={}",
                        deleteEvent.chunkId(), deleteEvent.docId());
                return;
            }
            esIndexManager.deleteChunks(List.of(deleteEvent.chunkId()));
            vectorDeleter.accept(deleteEvent.chunkId());
            log.info("[IndexConsumer] 索引删除完成 chunkId={} docId={}",
                    deleteEvent.chunkId(), deleteEvent.docId());
            return;
        }

        ChunkIndexEvent event = parse(message, objectMapper);

        // 先写 ES：失败则抛异常，消息不被确认，走重试
        Map<String, Map<String, Object>> documents = Map.of(
                event.chunkId(),
                EsIndexManager.chunkDocument(
                        event.chunkId(),
                        event.docId(),
                        event.version(),
                        event.content(),
                        event.tenantId(),
                        event.bizDomain(),
                        event.permissionTags(),
                        event.aclGroups()));
        esIndexManager.bulkIndex(documents);

        // 再写向量库：同样失败即不确认
        vectorWriter.accept(event);

        log.info("[IndexConsumer] 索引写入完成 chunkId={} docId={} version={}",
                event.chunkId(), event.docId(), event.version());
    }

    private static ChunkIndexEvent parse(MessageView message, ObjectMapper objectMapper) {
        ByteBuffer body = message.getBody();
        byte[] bytes = new byte[body.remaining()];
        body.get(bytes);
        try {
            return objectMapper.readValue(new String(bytes, StandardCharsets.UTF_8), ChunkIndexEvent.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("事件报文解析失败: " + e.getMessage(), e);
        }
    }

    private static ChunkDeleteEvent parseDelete(MessageView message, ObjectMapper objectMapper) {
        ByteBuffer body = message.getBody();
        byte[] bytes = new byte[body.remaining()];
        body.get(bytes);
        try {
            return objectMapper.readValue(new String(bytes, StandardCharsets.UTF_8),
                    ChunkDeleteEvent.class);
        } catch (Exception e) {
            throw new IllegalArgumentException("删除事件报文解析失败: " + e.getMessage(), e);
        }
    }
}
