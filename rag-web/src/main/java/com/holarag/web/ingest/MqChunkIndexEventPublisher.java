package com.holarag.web.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.mq.producer.MessageSender;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MQ 的分片索引事件发布。
 *
 * <p>UPSERT 与 DELETE 用<b>标签</b>区分（而非靠消息体猜形状）：消费者按标签分发，
 * 新增标签不影响既有消费逻辑。
 */
public class MqChunkIndexEventPublisher implements ChunkIndexEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(MqChunkIndexEventPublisher.class);

    /** 写入事件标签。 */
    public static final String TAG_UPSERT = "UPSERT";

    /** 删除事件标签。 */
    public static final String TAG_DELETE = "DELETE";

    private final MessageSender sender;
    private final ObjectMapper objectMapper;
    private final String indexTopic;

    public MqChunkIndexEventPublisher(MessageSender sender, ObjectMapper objectMapper, String indexTopic) {
        this.sender = sender;
        this.objectMapper = objectMapper;
        this.indexTopic = indexTopic;
    }

    @Override
    public void publishUpsert(List<ChunkIndexEvent> events) {
        for (ChunkIndexEvent event : events) {
            sender.send(indexTopic, TAG_UPSERT, toJson(event));
        }
        log.debug("[IndexPublisher] 写入事件已投递 count={} topic={}", events.size(), indexTopic);
    }

    @Override
    public void publishDelete(List<ChunkDeleteEvent> events) {
        for (ChunkDeleteEvent event : events) {
            sender.send(indexTopic, TAG_DELETE, toJson(event));
        }
        log.debug("[IndexPublisher] 删除事件已投递 count={} topic={}", events.size(), indexTopic);
    }

    private String toJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("索引事件序列化失败", e);
        }
    }
}
