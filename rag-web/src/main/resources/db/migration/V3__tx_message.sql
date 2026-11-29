-- ============================================================
-- V1.0 RocketMQ 事务消息：本地事务日志 + 消费幂等
-- 对应 README §2.5.1
--
-- 为什么需要 tx_log（事务日志）表：
--   RocketMQ 事务消息的时序是「先发半消息 → 再执行本地事务 → 再通知 Broker
--   提交/回滚」。若 Producer 在「本地事务已提交」与「通知 Broker」之间宕机，
--   Broker 会发起事务回查（checkLocalTransaction），要求 Producer 给出确定结论。
--   而这个结论必须来自**持久化状态**——不能依赖内存里的 boolean，否则服务重启
--   后回查无从判断，消息会被反复回查直至超过 transactionCheckMax（默认 15 次）
--   后被静默丢弃。
--
--   tx_log 就是这个持久化状态源：业务写与 tx_log 写在同一 MySQL 事务内，
--   提交则 tx_log 存在且为 COMMITTED，回查据此返回 COMMIT_MESSAGE；
--   回查时若查不到记录，返回 UNKNOWN 让 Broker 继续回查，而非武断回滚。
--
-- 与 Outbox 方案的差异：
--   tx_log 是**事务状态表**（记录本地事务结论），不是**待投递队列**。
--   投递由 RocketMQ 事务消息机制承担，不需要 Relay 轮询组件，
--   因此没有 outbox_event.status/next_retry_at/retry_count 这一套投递状态机。
-- ============================================================

CREATE TABLE IF NOT EXISTS tx_log (
    tx_id           VARCHAR(128) NOT NULL COMMENT '事务 ID，同时写入消息 keys，供 Broker 回查时定位',
    aggregate_type  VARCHAR(32)  NOT NULL DEFAULT 'DOC' COMMENT '聚合类型',
    aggregate_id    CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '聚合根 ID（doc_id）',
    tenant_id       VARCHAR(64)  NOT NULL COMMENT '租户 ID',
    version         BIGINT UNSIGNED NOT NULL COMMENT '本次事务对应的文档版本号，消费者据此 last-write-wins',
    operation       VARCHAR(16)  NOT NULL COMMENT 'UPSERT / DELETE',
    status          VARCHAR(16)  NOT NULL COMMENT 'COMMITTED / ROLLBACK，本地事务结论',
    payload         JSON         DEFAULT NULL COMMENT '事件载荷，供补偿扫描重投时复用',
    created_at      TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at      TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (tx_id),
    UNIQUE KEY uk_tx_log_agg (aggregate_id, version, operation),
    KEY idx_tx_log_status (status),
    KEY idx_tx_log_created (created_at),
    CONSTRAINT ck_tx_log_operation CHECK (operation IN ('UPSERT', 'DELETE')),
    CONSTRAINT ck_tx_log_status CHECK (status IN ('COMMITTED', 'ROLLBACK'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'RocketMQ 事务消息本地事务日志（回查依据）';


-- ============================================================
-- V1.1 消费幂等 + 索引版本绑定
-- 对应 README §2.9 / §7.2 / §7.5 第 4 项
-- ============================================================

CREATE TABLE IF NOT EXISTS mq_idempotent (
    msg_id           VARCHAR(128) NOT NULL COMMENT '消息唯一 ID，消费幂等键',
    consumer_group   VARCHAR(64)  NOT NULL DEFAULT 'rag-ingest' COMMENT '消费组',
    topic            VARCHAR(128) DEFAULT NULL,
    consumed_at      TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),

    PRIMARY KEY (msg_id, consumer_group),
    KEY idx_mq_idempotent_time (consumed_at)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'MQ 消费幂等记录';


CREATE TABLE IF NOT EXISTS index_version (
    index_version    VARCHAR(64)  NOT NULL COMMENT '索引版本标识',
    embedding_model  VARCHAR(128) NOT NULL COMMENT 'Embedding 模型标识',
    dimension        INT UNSIGNED NOT NULL COMMENT '向量维度',
    collection_name  VARCHAR(128) NOT NULL COMMENT 'Qdrant collection 名',
    status           VARCHAR(16)  NOT NULL DEFAULT 'BUILDING' COMMENT 'BUILDING/ACTIVE/SWITCHING/RETIRED',
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    activated_at     TIMESTAMP(3) DEFAULT NULL,

    PRIMARY KEY (index_version),
    KEY idx_index_version_status (status),
    CONSTRAINT ck_index_version_status CHECK (status IN ('BUILDING', 'ACTIVE', 'SWITCHING', 'RETIRED'))
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '索引版本绑定，防止换 Embedding 模型后新旧向量混检';

