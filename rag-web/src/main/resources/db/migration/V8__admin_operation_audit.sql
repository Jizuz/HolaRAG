-- ============================================================
-- V1.0 补齐：管理面写操作审计
-- 对应 OpenSpec 变更 add-admin-operation-audit
--
-- 为什么需要：
--   audit_query_log 只覆盖**检索**侧（谁查了什么、召回了哪些分片）。
--   知识库管理面的编辑 / 软删 / 恢复 / 重建索引此前**不留任何痕迹**——
--   操作者、时间、目标文档全部丢失。误删或改错时无法回答「谁做的」，
--   而审计一旦缺失就补不回来（补记等于伪造）。
--
-- 与 audit_query_log 的边界：
--   检索审计的列（两路候选数 / 过滤明细 / 耗时）对管理操作大半无意义；
--   管理操作要记的是「谁 / 何时 / 对哪个文档 / 做了什么 / 结果如何」。
--   两种语义分表，查询与保留策略各自演进。
--
-- 只增不改：既有表结构与语义均不变。
-- ============================================================

CREATE TABLE IF NOT EXISTS audit_admin_log (
    id          BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
    trace_id    VARCHAR(64)  NOT NULL COMMENT '全链路 trace_id',
    user_id     VARCHAR(128) NOT NULL COMMENT '操作者（网关注入的最终用户）',
    tenant_id   VARCHAR(64)  NOT NULL COMMENT '租户',
    biz_domain  VARCHAR(64)  DEFAULT NULL COMMENT '业务域（被拒时可能为空）',
    doc_id      CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '目标文档',
    operation   VARCHAR(32)  NOT NULL COMMENT 'EDIT / DELETE / RESTORE / REINDEX',
    outcome     VARCHAR(16)  NOT NULL COMMENT 'OK / DENIED / FAILED',
    detail      JSON         DEFAULT NULL COMMENT '补充信息（拒绝原因、版本等）',
    created_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '发生时间',

    PRIMARY KEY (id),
    KEY idx_admin_user_time (user_id, created_at),
    KEY idx_admin_doc_time (doc_id, created_at),
    KEY idx_admin_operation_time (operation, created_at),
    CONSTRAINT ck_admin_outcome CHECK (outcome IN ('OK', 'DENIED', 'FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '知识库管理写操作审计（谁/何时/对哪个文档/做了什么/结果）';
