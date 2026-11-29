-- ============================================================
-- V1.0 核心检索链路：文档主表 + 分片表
-- 对应 README §2.8 / §2.9
--
-- 设计要点：
--   1. doc_info / doc_chunk 的 status 字段是分片级生命周期的载体，
--      文档更新时旧 version 分片置 DELETED（README §2.5.1）；
--   2. chunk_id 由 UUIDv5(doc_id + content_hash + occurrence_no) 派生，
--      内容寻址 => 重复消费天然幂等；occurrence_no 用于区分
--      同一文档内内容完全相同的多个分片（避免 UUID 碰撞导致丢片）；
--   3. tenant_id NOT NULL，权限相关字段（permission_tag / acl_group）
--      与 doc_info 保持一致，由写入链路单点维护。
-- ============================================================

CREATE TABLE IF NOT EXISTS doc_info (
    doc_id           CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '文档 ID',
    tenant_id        VARCHAR(64)  NOT NULL COMMENT '租户 ID，所有查询强制携带该维度',
    object_key       VARCHAR(512) NOT NULL COMMENT 'MinIO 原始文件 object key',
    doc_type         VARCHAR(32)  NOT NULL COMMENT '文档类型，决定 Chunker 路由策略',
    biz_domain       VARCHAR(64)  NOT NULL COMMENT '业务域标签',
    owner_dept       VARCHAR(64)  DEFAULT NULL COMMENT '归属部门',
    permission_tag   JSON         NOT NULL COMMENT '权限标签数组，语义：任一命中即可见(OR)',
    acl_group        JSON         NOT NULL COMMENT '授权组数组，语义：组间 OR、组内 AND',
    status           VARCHAR(16)  NOT NULL DEFAULT 'PENDING'
                     COMMENT 'PENDING/PARSING/ACTIVE/DELETED/PARSE_FAILED',
    status_reason    VARCHAR(255) DEFAULT NULL COMMENT '状态原因，如 PARSE_FAILED_OCR',
    content_hash     CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '文档指纹 SHA-256',
    version          BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '单调递增版本号，每次内容变更 +1',
    doc_version_no   INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '生效版本号(展示用)',
    prev_version_id  CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '上一版本 doc_id，用于回滚',
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (doc_id),
    KEY idx_doc_info_tenant (tenant_id, status),
    KEY idx_doc_info_status_updated (status, updated_at),
    KEY idx_doc_info_content_hash (tenant_id, content_hash),
    CONSTRAINT ck_doc_info_status CHECK (status IN
        ('PENDING', 'PARSING', 'ACTIVE', 'DELETED', 'PARSE_FAILED')),
    CONSTRAINT ck_doc_info_json CHECK (JSON_TYPE(permission_tag) = 'ARRAY'
                                    AND JSON_TYPE(acl_group) = 'ARRAY')
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '文档主表（MySQL 为权威数据源）';


CREATE TABLE IF NOT EXISTS doc_chunk (
    chunk_id         CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL
                     COMMENT 'UUIDv5(doc_id + content_hash + occurrence_no) 派生，内容寻址幂等',
    doc_id           CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '关联文档 ID',
    chunk_text       MEDIUMTEXT   NOT NULL COMMENT '分片完整文本',
    doc_type         VARCHAR(32)  NOT NULL COMMENT '文档类型',
    heading_path     VARCHAR(1024) DEFAULT NULL COMMENT '章节路径',
    chunk_strategy   VARCHAR(64)  NOT NULL COMMENT '分块策略名称',
    tenant_id        VARCHAR(64)  NOT NULL COMMENT '租户 ID',
    biz_domain       VARCHAR(64)  NOT NULL COMMENT '业务域',
    permission_tag   JSON         NOT NULL COMMENT '权限标签数组，OR 语义',
    acl_group        JSON         NOT NULL COMMENT '授权组数组',
    content_hash     CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '分片指纹 SHA-256',
    occurrence_no    SMALLINT UNSIGNED NOT NULL DEFAULT 0
                     COMMENT '同 doc 内相同 content_hash 的出现序号，区分重复分片',
    vector_indexed   TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否已写入向量库',
    status           VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE/DELETED（历史版本分片失效）',
    version          BIGINT UNSIGNED NOT NULL DEFAULT 1 COMMENT '分片所属文档版本号',
    doc_version_no   INT UNSIGNED NOT NULL DEFAULT 1 COMMENT '所属生效版本号',
    index_version    VARCHAR(64)  DEFAULT NULL COMMENT '向量所属索引版本，防止换模型后新旧向量混检',
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (chunk_id),
    UNIQUE KEY uk_chunk_doc_content_occ (doc_id, content_hash, occurrence_no),
    KEY idx_doc_status (doc_id, status),
    KEY idx_vector_indexed (vector_indexed),
    KEY idx_content_hash (content_hash),
    KEY idx_tenant_domain (tenant_id, biz_domain),
    FULLTEXT KEY ft_chunk_text (chunk_text) WITH PARSER ngram,
    CONSTRAINT fk_chunk_doc FOREIGN KEY (doc_id) REFERENCES doc_info (doc_id)
        ON DELETE CASCADE ON UPDATE CASCADE,
    CONSTRAINT ck_chunk_status CHECK (status IN ('ACTIVE', 'DELETED')),
    CONSTRAINT ck_chunk_json CHECK (JSON_TYPE(permission_tag) = 'ARRAY'
                                 AND JSON_TYPE(acl_group) = 'ARRAY')
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = 'Chunk 分片表（含 ngram 全文索引，支撑关键词召回通路）';

