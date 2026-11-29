package com.holarag.mq.idempotent;

/**
 * 消费幂等存储。
 *
 * <p><b>必须落在共享存储上</b>（数据库表）。若使用进程内集合，多实例部署时
 * 实例 A 处理过的消息被投递到实例 B 时，B 无从得知已被处理，会重复执行业务处理。
 */
public interface IdempotencyStore {

    /**
     * 判断消息是否已被处理。
     *
     * @param msgId         消息 ID
     * @param consumerGroup 消费组
     */
    boolean isHandled(String msgId, String consumerGroup);

    /**
     * 标记消息为已处理。
     *
     * @return true 表示本次调用完成了标记（即首次处理）；false 表示此前已处理过
     */
    boolean markIfAbsent(String msgId, String consumerGroup);

    /**
     * 清理超出保留期的幂等记录。
     *
     * <p>保留期必须长于消息最大重投窗口，否则清理后重投的消息会被重复处理。
     *
     * @param retentionMillis 保留期毫秒数
     * @return 清理条数
     */
    int cleanupExpired(long retentionMillis);
}
