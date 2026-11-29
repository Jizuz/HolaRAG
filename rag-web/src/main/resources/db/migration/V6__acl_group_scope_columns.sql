-- ============================================================
-- V1.0 补齐：授权组承载业务域与权限标签
-- 对应 README §7.1「权限标签与组映射落表，避免标签硬编码在代码里」
--
-- 为什么现在补：
--   V2 建 acl_group 时只留了 group_id / group_name / tenant_id，
--   没有「组 → 业务域 / 权限标签」的映射。结果是：
--     1. 服务端无法从 acl_user_group 求出用户的可见业务域与可见标签——
--        「查 acl_user_group 求交集」没有可交集的对象；
--     2. 权限标签只能硬编码在代码里或退化为空，
--        等于把「标签」这一层从数据模型里抹掉。
--   本迁移补齐这两列，使可见范围完全由数据推导：
--     用户 → acl_user_group → 组 → (biz_domain, permission_tag)
--
-- 语义：
--   biz_domain      —— 组归属的业务域，单值（doc_chunk.biz_domain 亦为单值）；
--   permission_tag  —— 组内权限标签数组，组内 AND、组间 OR（README §7.1 权限模型）。
--
-- 兼容性：新增列均可空，既有行不受影响；解析时按「空集」处理——
--   既有的组不会凭空获得可见范围，必须显式补齐业务域才生效。
-- ============================================================

ALTER TABLE acl_group
    ADD COLUMN biz_domain VARCHAR(64) DEFAULT NULL
        COMMENT '组归属业务域，与 doc_chunk.biz_domain 词表一致' AFTER tenant_id,
    ADD COLUMN permission_tag JSON DEFAULT NULL
        COMMENT '组内权限标签数组（组内 AND、组间 OR）' AFTER biz_domain,
    ADD CONSTRAINT ck_acl_group_json CHECK (
        permission_tag IS NULL OR JSON_TYPE(permission_tag) = 'ARRAY');
