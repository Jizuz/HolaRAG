# Proposal

## Why

HolaRAG 目前只有架构文档，没有任何可执行的持久化层定义。README（v1.2）已在评审中收口了 12 张表的设计，但这些定义散落在 Markdown 表格中，无法被应用加载、无法版本化、无法在评审之外被验证。

本次变更把 README §2.8 / §2.9 的表设计落成 Flyway 迁移脚本，并在本地 `hola_rag` 实例上实际建表并验证，从而让后续编码有确定且已验证的 schema 基线。

## What Changes

- 新增 Flyway 迁移脚本目录 `src/main/resources/db/migration/`，按职责分为 4 个版本：
  - `V1__core_schema.sql`：`doc_info`、`doc_chunk`（含 ngram FULLTEXT 索引）
  - `V2__auth_audit.sql`：`acl_group`、`acl_user_group`、`audit_query_log`
  - `V3__tx_message.sql`：`tx_log`（RocketMQ 事务消息本地事务日志）、`mq_idempotent`、`index_version`
  - `V4__ops_governance.sql`：`reconcile_report`、`rebuild_task`、`ingest_task`、`dlq_review`
- 在 `hola_rag` 实例创建全部 12 张表，并逐项验证约束与检索能力（见 tasks 验收项）。
- 不引入任何 Spring Boot 代码骨架：本变更只交付 schema，应用工程与 Flyway 依赖的引入属于后续变更。

## Capabilities

- **New Capabilities**：
  - `document-metadata-storage`：文档主表与分片表的持久化结构，及其生命周期与约束语义。
  - `access-control-storage`：授权组与用户组映射、检索审计的持久化结构，以及「用户身份仅来自网关注入身份头」的可见范围判定约束。
  - `event-delivery-storage`：RocketMQ 事务消息的本地事务日志与消费幂等的持久化结构。
  - `ops-governance-storage`：对账、重建、失败任务、死信复核的持久化结构。
- **Modified Capabilities**：无（项目尚无既有 spec）。

## Impact

- **数据库**：`hola_rag` 库新增 12 张表，均为新建，不影响既有库（本实例此前无业务表）。
- **代码**：新增迁移脚本目录；应用侧需要后续引入 `flyway-core` 依赖并配置 `spring.flyway.locations`。
- **依赖**：无新增运行时依赖（Flyway 依赖属后续变更）。
- **风险**：权限表与审计表**无法事后补齐历史数据**，故本变更必须一次性建全 V1.0 必需表，不可拆分到后续版本。

