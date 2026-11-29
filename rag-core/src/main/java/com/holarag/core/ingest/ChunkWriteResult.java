package com.holarag.core.ingest;

import java.util.List;

/**
 * 分片写入结果。
 *
 * @param accepted 已入库分片数
 * @param rejected 被拒绝入库的分片及原因（缺租户 / 授权组的分片无法参与权限过滤）
 */
public record ChunkWriteResult(int accepted, List<RejectedChunk> rejected) {

    public ChunkWriteResult {
        rejected = rejected == null ? List.of() : List.copyOf(rejected);
    }

    /**
     * 被拒绝入库的分片。
     *
     * @param content 分片正文（截断后用于日志定位）
     * @param reason  拒绝原因
     */
    public record RejectedChunk(String content, String reason) {
    }
}
