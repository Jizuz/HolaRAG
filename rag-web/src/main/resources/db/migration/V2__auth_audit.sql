-- ============================================================
-- V1.0 权限与审计：授权组 + 用户组映射 + 检索审计
-- 对应 README §2.9 / §7.1
--
-- 权限模型（README §2.4.1）：
--   permission_tag —— OR 语义，任一命中即可见，Qdrant 侧 MatchAny 可精确表达；
--   acl_group      —— 组间 OR、组内 AND。AND 语义由「组」承载，
--                     而不是把 AND 直接建模到过滤字段上
--                     （Qdrant filter 无「数组包含全部」算子，见 README §2.4.1 反模式警告）。
--
-- 这三张表无法事后补齐历史数据，必须在 V1.0 建好。
-- ============================================================

CREATE TABLE IF NOT EXISTS acl_group (
    group_id         VARCHAR(64)  NOT NULL COMMENT '授权组 ID',
    group_name       VARCHAR(128) NOT NULL COMMENT '组名称',
    tenant_id        VARCHAR(64)  NOT NULL COMMENT '所属租户',
    description      VARCHAR(512) DEFAULT NULL COMMENT '组语义说明，注明组内 AND 约束',
    enabled          TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '是否启用',
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),

    PRIMARY KEY (group_id),
    KEY idx_acl_group_tenant (tenant_id, enabled)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '授权组定义，承载 AND 语义的强约束';


CREATE TABLE IF NOT EXISTS acl_user_group (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    user_id          VARCHAR(128) NOT NULL COMMENT '用户/服务账号 ID',
    group_id         VARCHAR(64)  NOT NULL COMMENT '授权组 ID',
    tenant_id        VARCHAR(64)  NOT NULL COMMENT '所属租户',
    enabled          TINYINT(1)   NOT NULL DEFAULT 1,
    created_at       TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),

    PRIMARY KEY (id),
    UNIQUE KEY uk_acl_user_group (user_id, group_id),
    KEY idx_acl_user_group_user (user_id, enabled),
    KEY idx_acl_user_group_group (group_id),
    CONSTRAINT fk_acl_user_group_group FOREIGN KEY (group_id) REFERENCES acl_group (group_id)
        ON DELETE CASCADE ON UPDATE CASCADE
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '用户 → 授权组映射';


CREATE TABLE IF NOT EXISTS audit_query_log (
    id               BIGINT UNSIGNED NOT NULL AUTO_INCREMENT,
    trace_id         VARCHAR(64)  NOT NULL COMMENT '全链路 trace_id',
    app_id           VARCHAR(64)  NOT NULL COMMENT '调用方应用 ID',
    user_id          VARCHAR(128) DEFAULT NULL COMMENT '用户 ID',
    tenant_id        VARCHAR(64)  NOT NULL COMMENT '租户 ID',
    query_text       TEXT         DEFAULT NULL COMMENT '原始 query，按合规要求脱敏',
    query_hash       CHAR(64)     CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT 'query 哈希',
    vector_candidates  INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '向量通路候选数',
    keyword_candidates INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '关键词通路候选数',
    after_filter_count  INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '回表校验后存活数',
    filtered_chunk_ids  JSON         DEFAULT NULL COMMENT '被过滤掉的 chunk_id 及原因',
    returned_chunk_ids  JSON         DEFAULT NULL COMMENT '最终返回的 chunk_id 列表',
    returned_count      INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '返回条数',
    degraded            TINYINT(1)   NOT NULL DEFAULT 0 COMMENT '是否发生降级',
    mode                VARCHAR(32)  DEFAULT NULL COMMENT '检索模式：both/keyword_only/no_vector/no_keyword/none',
    latency_ms          INT UNSIGNED NOT NULL DEFAULT 0 COMMENT '总耗时',
    created_at          TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '保留 ≥ 180 天',

    PRIMARY KEY (id),
    KEY idx_audit_trace (trace_id),
    KEY idx_audit_user_time (user_id, created_at),
    KEY idx_audit_app_time (app_id, created_at),
    KEY idx_audit_created (created_at),
    CONSTRAINT ck_audit_json CHECK (filtered_chunk_ids IS NULL OR JSON_TYPE(filtered_chunk_ids) = 'ARRAY')
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci
  COMMENT = '检索审计日志（可按 user_id 还原一次完整检索）';

