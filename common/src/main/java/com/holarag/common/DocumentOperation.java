package com.holarag.common;

/**
 * 文档变更事件的操作类型。
 *
 * <p><b>放在 common 是因为两侧都要用</b>：写入侧（{@code rag-core}）据此写
 * {@code tx_log.operation}，消息侧（{@code rag-mq}）据此打消息标签与分流。
 * 两边各写一份字面量迟早会写歪——标签与事务日志不一致时，
 * Broker 回查会拿到错误的操作类型。
 *
 * <p>取值必须落在 {@code tx_log.operation} 的检查约束内：
 * {@code UPSERT} / {@code DELETE}。
 */
public final class DocumentOperation {

    /** 写入 / 更新。 */
    public static final String UPSERT = "UPSERT";

    /** 删除。 */
    public static final String DELETE = "DELETE";

    private DocumentOperation() {
    }
}
