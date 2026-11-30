package com.holarag.core.ingest;

/**
 * 分片在权威源中的状态查询。
 *
 * <p><b>存在的理由</b>：索引侧的删除事件与恢复事件是两条独立消息，
 * 跨队列时到达顺序不可靠。若一条过期的删除事件在文档恢复之后落地，
 * 会把刚恢复的分片从索引里抹掉——表现为「搜不到」而非报错。
 * 删除前以权威源为准，是本仓库一贯的原则（README §2.5.4）。
 */
public interface ChunkStatusRepository {

    /**
     * 判断分片在权威源中是否处于生效状态。
     *
     * @param chunkId 分片 ID
     * @return true 表示该分片当前生效（不得从索引中移除）
     */
    boolean isActive(String chunkId);
}
