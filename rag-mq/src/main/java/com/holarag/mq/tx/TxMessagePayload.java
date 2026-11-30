package com.holarag.mq.tx;

import com.holarag.common.DocumentOperation;

/**
 * 文档变更事件载荷。
 *
 * @param docId     文档 ID
 * @param tenantId  租户 ID
 * @param version   版本号，消费者据此做 last-write-wins
 * @param operation 操作类型：UPSERT / DELETE
 */
public record TxMessagePayload(String docId, String tenantId, long version, String operation) {

    public static final String OP_UPSERT = DocumentOperation.UPSERT;
    public static final String OP_DELETE = DocumentOperation.DELETE;
}
