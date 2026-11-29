package com.holarag.core.ingest;

/**
 * 入库结果。
 *
 * @param docId     文档 ID
 * @param status    终态：{@link #STATUS_ACTIVE} / {@link #STATUS_PARSE_FAILED}
 * @param reason    失败原因（成功时为 null）
 * @param chunkCount 实际入库分片数
 * @param rejectedCount 被拒绝入库的分片数
 * @param contentHash  正文指纹（解析成功后有值，用于内容级去重判定）
 */
public record IngestResult(String docId,
                            String status,
                            String reason,
                            int chunkCount,
                            int rejectedCount,
                            String contentHash) {

    public IngestResult(String docId, String status, String reason, int chunkCount) {
        this(docId, status, reason, chunkCount, 0, null);
    }

    public IngestResult(String docId, String status, String reason, int chunkCount,
                        int rejectedCount) {
        this(docId, status, reason, chunkCount, rejectedCount, null);
    }

    /** 入库成功：文档可被检索。 */
    public static final String STATUS_ACTIVE = "ACTIVE";

    /** 解析失败：文档不产生任何分片，等待重试或人工处理。 */
    public static final String STATUS_PARSE_FAILED = "PARSE_FAILED";
}
