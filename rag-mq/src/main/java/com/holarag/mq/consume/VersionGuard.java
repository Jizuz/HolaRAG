package com.holarag.mq.consume;

import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 版本过期判定：消息携带的版本低于权威源当前版本时判定为过期。
 *
 * <p>过期消息必须丢弃而非覆盖——覆盖会让用户看到已撤销的旧版本内容。
 */
public class VersionGuard {

    private static final Logger log = LoggerFactory.getLogger(VersionGuard.class);

    /** 权威源当前版本供给器；返回 null 表示文档不存在或已删除。 */
    private final Supplier<Long> currentVersionSupplier;

    public VersionGuard(Supplier<Long> currentVersionSupplier) {
        this.currentVersionSupplier = currentVersionSupplier;
    }

    /**
     * 判断事件是否过期。
     *
     * @param eventVersion 消息携带的版本号
     * @return true 表示过期，应跳过
     * @throws RuntimeException 权威源查询失败时向上抛出，交由消费框架重试
     */
    public boolean isExpired(long eventVersion) {
        Long current = currentVersionSupplier.get();
        if (current == null) {
            // 权威源中无有效记录（已删除或不存在），事件视为过期
            return true;
        }
        return eventVersion < current;
    }

    /**
     * 安全版本判定：权威源查询异常时返回 false（不判定为过期），
     * 使消息保留并交由重试机制处理，而不是被静默丢弃。
     */
    public boolean isExpiredSafely(long eventVersion) {
        try {
            return isExpired(eventVersion);
        } catch (RuntimeException e) {
            log.warn("[VersionGuard] 查询权威源版本失败，保留消息等待重试: {}", e.getMessage());
            return false;
        }
    }
}
