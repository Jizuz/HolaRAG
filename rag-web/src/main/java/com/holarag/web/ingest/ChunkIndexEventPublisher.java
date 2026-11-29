package com.holarag.web.ingest;

import java.util.List;

/**
 * 分片索引事件发布。
 *
 * <p>索引写入（ES + 向量）走 MQ，与文档变更事件分属两个主题、两个消费组——
 * 同一消费组内消息是负载均衡的，两个消费组各拿一份（design D6）。
 */
public interface ChunkIndexEventPublisher {

    /**
     * 发布分片写入事件。
     */
    void publishUpsert(List<ChunkIndexEvent> events);

    /**
     * 发布分片删除事件（对应权威源已置 DELETED 的分片）。
     */
    void publishDelete(List<ChunkDeleteEvent> events);
}
