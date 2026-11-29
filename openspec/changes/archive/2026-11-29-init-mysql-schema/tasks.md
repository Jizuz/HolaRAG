# Tasks

## 1. 核心检索链路表结构

- [x] 1.1 创建 `doc_info` 表：含 `tenant_id` NOT NULL、`permission_tag`/`acl_group` JSON 数组、`status` 与 CHECK 约束、`version`/`doc_version_no`/`prev_version_id` 版本字段（验证：`SHOW CREATE TABLE doc_info` 确认字段与约束齐全）
- [x] 1.2 创建 `doc_chunk` 表：含 `chunk_id`/`doc_id`/`chunk_text` MEDIUMTEXT、`occurrence_no`、分片级 `status` 与 `vector_indexed`、`index_version`（验证：同上）
- [x] 1.3 建立 ngram 全文索引与全部二级索引：`FULLTEXT (chunk_text) WITH PARSER ngram`、`idx_doc_status`、`idx_vector_indexed`、`idx_content_hash`、`idx_tenant_domain`（验证：`SHOW INDEX FROM doc_chunk` 逐项核对）
- [x] 1.4 建立唯一键与外键：`uk_chunk_doc_content_occ (doc_id, content_hash, occurrence_no)`、`fk_chunk_doc` 级联删除（验证：见 4.2、4.3 的约束拒绝用例）

## 2. 权限、审计与事件投递表结构

- [x] 2.1 创建 `acl_group` 与 `acl_user_group`，含租户维度、唯一键 `(user_id, group_id)`、级联删除（验证：见 4.4 授权组联查用例）
- [x] 2.2 创建 `audit_query_log`，含两路候选数、过滤明细、返回分片、`degraded`/`mode`/耗时与 JSON 数组 CHECK（验证：`SHOW CREATE TABLE audit_query_log` 确认字段齐全）
- [x] 2.3 创建 `tx_log`（RocketMQ 事务消息本地事务日志），含 `tx_id` 主键、`uk_tx_log_agg (aggregate_id, version, operation)` 唯一键、`status`/`operation` CHECK 与 `idx_tx_log_status` / `idx_tx_log_created`（验证：回查查询能按 `tx_id` 查出 COMMITTED；查不到返回 0 行即 UNKNOWN 语义；重复 `(agg, version, op)` 返回 ERROR 1062）
- [x] 2.4 创建 `mq_idempotent` 与 `index_version`（验证：同上）
- [x] 2.5 为 `doc_info` 补 `idx_doc_info_status_updated (status, updated_at)` 以支撑 PENDING 补偿扫描（验证：`SHOW INDEX FROM doc_info` 可见该索引）
- [x] 2.6 表结构切换：DROP `outbox_event`（Outbox 方案废弃），改用 `tx_log`（验证：`SHOW TABLES` 中 `outbox_event` 不存在、`tx_log` 存在）

## 3. 运维治理表结构

- [x] 3.1 创建 `reconcile_report`、`rebuild_task`、`ingest_task`、`dlq_review`，各含对应状态 CHECK 与查询索引（验证：`SELECT TABLE_NAME FROM information_schema.TABLES WHERE TABLE_SCHEMA='hola_rag'` 返回 12 张表）

## 4. 约束与检索能力验证

- [x] 4.1 应用迁移并确认 ngram 中文全文检索可命中且在多文档语料下相关度分值有区分（验证：写入 5 篇测试文档后 `MATCH(chunk_text) AGAINST('权限过滤' IN BOOLEAN MODE)` 得分非零且高于其他文档）
- [x] 4.2 验证 CHECK 约束生效：非法 `status`、非数组 JSON 均被拒绝（验证：分别返回 ERROR 3819）
- [x] 4.3 验证外键与唯一键生效：孤儿分片与重复 `(doc_id, content_hash, occurrence_no)` 均被拒绝（验证：分别返回 ERROR 1452、ERROR 1062）
- [x] 4.4 验证级联删除与权限交集：删除文档后分片同步消失；`JSON_OVERLAPS` 标签与组交集判定正确（验证：级联后计数为 0，交集查询返回预期分片）
- [x] 4.5 验证单字中文查询不命中，确认需在服务层降级为纯向量通路（验证：`MATCH ... AGAINST('混' IN BOOLEAN MODE)` 返回 0 行）
- [x] 4.6 清理全部测试数据，确认 12 张表均为空表（验证：逐表 `COUNT(*)` 均为 0）

## 5. 交付物

- [x] 5.1 迁移脚本置于 `src/main/resources/db/migration/`，命名符合 Flyway `V<版本>__<描述>.sql` 约定，脚本内不含任何连接凭据（验证：脚本全文无 `password`/`jdbc:` 字样）
- [x] 5.2 OpenSpec 变更四件套齐备并通过校验（验证：`openspec validate init-mysql-schema` 通过）
- [x] 5.3 鉴权方案与 DubheHub Agent 网关 + mcp-servers 的既有令牌链路对齐，落入 README §7.1.1（验证：§7.1.1 完整给出四类令牌、传输头、解析规则与待落地项；§2.4/§2.6/§3.2/§7.6 同步引用）

## Workflow follow-up

- 后续变更引入 Spring Boot 工程骨架时，加入 `flyway-core` 依赖与 `spring.flyway.locations` 配置；已手工应用的 4 个版本需通过 `baselineOnMigrate=true` 或 `baseline()` 处理，避免 Flyway 重复执行。
- 后续变更实现 RocketMQ 事务消息生产端：半消息发送 + 本地事务执行 + 提交通知；`tx_log` 与业务写在同一 MySQL 事务内落库（README §2.5.1）。
- 后续变更实现事务回查（`checkLocalTransaction`）：按 `tx_id` 查**主库** `tx_log`，查到按状态判定，查不到返回 UNKNOWN 让 Broker 继续回查。
- 后续变更实现 PENDING 补偿扫描：扫描 `doc_info.status='PENDING'` 且 `updated_at` 超阈值文档，比对 `tx_log` 判定是「事务已提交但消息未消费」（重新投递）还是「事务未提交」（告警）。
- 后续变更配置独立事务消息 Producer Group（`rag-tx-producer-group`），并为消费失败的延迟重投改用普通消息 + `mq_idempotent` 去重。
- 后续变更定义 `tx_log` 保留期与归档策略（建议 7 天，超出回查窗口即可清理）。
- 后续变更在 mcp-servers 侧接入 HolaRAG 的 `retrieve` 工具：**从请求头读取** `X-User-Id` / `X-User-Scopes`（**不作为工具入参**），并由 WebClient 拦截器透传身份头至 RAG 应用 `POST /retrieve`。
- 后续变更在 RAG 应用侧实现 `GatewayIdentityResolver`：解析网关注入的身份头 → 查 `acl_user_group` → 计算可见 `tenant_id`/`biz_domain`/`permission_tag`/`acl_group` 集合 → 注入检索上下文。
- 后续变更在 mcp-servers 侧按既有 `X-MCP-Token` 语义实现来源校验：`enabled=true` 且 token 为空 → fail-safe 全拒；身份头缺失 → 401，不降级为全库检索。
- 后续变更在 DubheHub 控制面注册 HolaRAG 工具元数据：`required_scopes` 声明为 `kb:{biz_domain}:read` 形态，`owner_param` 指向 `biz_domain` 入参。

