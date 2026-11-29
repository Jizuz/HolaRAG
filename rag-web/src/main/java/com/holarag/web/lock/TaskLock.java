package com.holarag.web.lock;

/**
 * 定时任务互斥锁。
 *
 * <p>多实例部署下，多个实例会在同一时刻到达同一任务的触发点。必须保证同一时刻
 * 仅一个实例执行，否则对账与全量重建这类破坏性操作会并发进入，造成索引损坏。
 *
 * <p>实现必须基于<b>共享存储</b>（MySQL），进程内锁在多实例下无效。
 */
public interface TaskLock {

    /**
     * 尝试获取锁。
     *
     * @param taskName 任务名
     * @return true 表示获取成功；false 表示其他实例已持锁，本次应跳过
     */
    boolean tryLock(String taskName);

    /**
     * 释放锁。
     *
     * @param taskName 任务名
     */
    void unlock(String taskName);
}
