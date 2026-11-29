-- ============================================================
-- V1.1/V1.2 运维与治理：对账报告、重建任务、失败任务、DLQ 复核
-- 对应 README §2.9 / §7.5
-- ============================================================

CREATE TABLE IF NOT EXISTS reconcile_report (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    missing_count    INT UNSIGNED NOT NULL DEFAULT 0 COMMENT 'MySQL 有 ACTIVE 且已索引，Qdrant 缺失',
    extra_count      INT UNSIGNED NOT NULL DEFAULT 0 COMMENT 'Qdrant 多余（MySQL 无 ACTIVE 记录）',
    inconsistent_count INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '状态不一致（vector_indexed 与实际不符）',
    repaired_count   INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '已自动修复数',
    threshold_exceeded TINYINT(1) NOT NULL DEFAULT 0 COMMENT '是否超过阈值（>0.1% 或绝对数 >100）需告警',
    detail           JSON         DEFAULT NULL COMMENT '差异明细（可回滚的修复动作记录）',
    started_at       TIMESTAMP(3) NOT NULL,
    finished_at      TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),
    KEY idx_reconcile_finished (finished_at),
    KEY idx_reconcile_threshold (threshold_exceeded, finished_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '对账差异报告，超阈值必须告警，不允许只静默修复';


CREATE TABLE IF NOT EXISTS rebuild_task (
    task_id          CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    index_version    VARCHAR(64)  NOT NULL COMMENT '目标索引版本',
    status           VARCHAR(16)  NOT NULL DEFAULT 'RUNNING' COMMENT 'RUNNING/PAUSED/DONE/FAILED',
    progress_cursor  VARCHAR(512) DEFAULT NULL COMMENT '进度游标，支持暂停/续跑',
    total_count      BIGINT UNSIGNED NOT NULL DEFAULT 0,
    processed_count  BIGINT UNSIGNED NOT NULL DEFAULT 0,
    rate_limit       INT UNSIGNED NOT NULL DEFAULT 500 COMMENT '令牌桶限速，chunk/s',
    last_error       VARCHAR(1024) DEFAULT NULL,
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (task_id),
    KEY idx_rebuild_status (status),
    KEY idx_rebuild_index_version (index_version),
    CONSTRAINT ck_rebuild_status CHECK (status IN ('RUNNING', 'PAUSED', 'DONE', 'FAILED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '全量重建进度（可暂停/续跑）';


CREATE TABLE IF NOT EXISTS ingest_task (
    task_id          CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    doc_id           CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    version          BIGINT UNSIGNED NOT NULL,
    task_type        VARCHAR(16)  NOT NULL COMMENT 'PARSE/CHUNK/EMBED',
    status           VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/RUNNING/SUCCESS/FAILED',
    retry_count      INT UNSIGNED NOT NULL DEFAULT 0,
    last_error       TEXT         DEFAULT NULL COMMENT '原始异常，供管理端查看',
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (task_id),
    UNIQUE KEY uk_ingest_task_doc_version_type (doc_id, version, task_type),
    KEY idx_ingest_task_status (status, created_at),
    KEY idx_ingest_task_doc (doc_id),
    CONSTRAINT ck_ingest_task_status CHECK (status IN ('PENDING', 'RUNNING', 'SUCCESS', 'FAILED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '解析/切分/向量化任务状态机与重试';


CREATE TABLE IF NOT EXISTS dlq_review (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    msg_id           VARCHAR(128) NOT NULL,
    topic            VARCHAR(128) DEFAULT NULL,
    payload          JSON         DEFAULT NULL,
    error_message    TEXT         DEFAULT NULL,
    status           VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/REPROCESSED/DISCARDED',
    reviewed_by      VARCHAR(128) DEFAULT NULL,
    reviewed_at      TIMESTAMP(3) DEFAULT NULL,
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),
    KEY idx_dlq_status (status, created_at),
    CONSTRAINT ck_dlq_status CHECK (status IN ('PENDING', 'REPROCESSED', 'DISCARDED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '死信队列人工查看与重投记录';

