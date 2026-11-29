package com.holarag.core.ingest;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 入库状态读写（{@code doc_info} 与 {@code ingest_task}）。
 *
 * <p><b>{@code doc_info.status} 是权威状态</b>：解析失败时置
 * {@code PARSE_FAILED} 并记录 {@code status_reason}，使失败文档成为可运营的状态
 * （可重试 / 可人工介入），而不是静默失败。
 *
 * <p><b>{@code ingest_task} 承担重试计数</b>：{@code retry_count} 记录失败次数，
 * {@code last_error} 保存原始异常——这是「解析失败可重试」场景的计数载体
 * （{@code doc_info} 不额外加列，避免表结构变更）。
 */
public class IngestRepository {

    private static final Logger log = LoggerFactory.getLogger(IngestRepository.class);

    /** {@code doc_info.status_reason} 列宽，超出部分截断。 */
    private static final int MAX_REASON_LENGTH = 255;

    /** 任务类型：解析。 */
    public static final String TASK_PARSE = "PARSE";

    /** 任务类型：切分。 */
    public static final String TASK_CHUNK = "CHUNK";

    private final JdbcTemplate jdbcTemplate;

    public IngestRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 标记文档进入解析中。
     */
    public void markParsing(String docId) {
        jdbcTemplate.update(
                "UPDATE doc_info SET status = 'PARSING', status_reason = NULL WHERE doc_id = ?",
                docId);
    }

    /**
     * 标记文档解析失败并记录原因。
     */
    public void markParseFailed(String docId, String reason) {
        jdbcTemplate.update(
                "UPDATE doc_info SET status = 'PARSE_FAILED', status_reason = ? WHERE doc_id = ?",
                truncate(reason), docId);
        log.warn("[Ingest] 文档解析失败 docId={} reason={}", docId, reason);
    }

    /**
     * 标记文档入库成功（同时落文档级内容指纹）。
     */
    public void markActive(String docId, String contentHash) {
        jdbcTemplate.update(
                "UPDATE doc_info SET status = 'ACTIVE', status_reason = NULL, content_hash = ?"
                        + " WHERE doc_id = ?",
                contentHash, docId);
    }

    /**
     * 开启一个任务（幂等）：已存在则重置为 RUNNING，<b>不清零 retry_count</b>。
     */
    public void beginTask(String docId, long version, String taskType) {
        jdbcTemplate.update("""
                INSERT INTO ingest_task (task_id, doc_id, version, task_type, status, retry_count)
                VALUES (?, ?, ?, ?, 'RUNNING', 0)
                ON DUPLICATE KEY UPDATE status = 'RUNNING', updated_at = CURRENT_TIMESTAMP(3)
                """,
                UUID.randomUUID().toString(), docId, version, taskType);
    }

    /**
     * 任务成功。
     */
    public void completeTask(String docId, long version, String taskType) {
        jdbcTemplate.update(
                "UPDATE ingest_task SET status = 'SUCCESS', last_error = NULL"
                        + " WHERE doc_id = ? AND version = ? AND task_type = ?",
                docId, version, taskType);
    }

    /**
     * 任务失败：失败次数 +1 并记录原始异常。
     *
     * <p>失败次数即重试消耗次数：第一次失败后 {@code retry_count=1}，
     * 表示该文档已被重试/重跑过一次而仍失败。
     */
    public void failTask(String docId, long version, String taskType, String error) {
        jdbcTemplate.update(
                "UPDATE ingest_task SET status = 'FAILED', retry_count = retry_count + 1,"
                        + " last_error = ? WHERE doc_id = ? AND version = ? AND task_type = ?",
                truncate(error), docId, version, taskType);
    }

    /**
     * 记录分片被拒的原因。
     *
     * <p><b>不累加失败次数</b>：权限字段缺失是配置/代码问题，重试不会变好——
     * 累加失败次数只会把它伪装成「可重试的偶发失败」。
     */
    public void recordChunkRejection(String docId, long version, String reasons) {
        jdbcTemplate.update(
                "UPDATE ingest_task SET status = 'FAILED', last_error = ?"
                        + " WHERE doc_id = ? AND version = ? AND task_type = ?",
                truncate(reasons), docId, version, TASK_CHUNK);
    }

    /**
     * 截断过长原因文本（列宽约束）。
     */
    static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= MAX_REASON_LENGTH ? value : value.substring(0, MAX_REASON_LENGTH);
    }
}
