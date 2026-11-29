# Design

## Context

本变更只交付持久化层（DDL + 迁移脚本），不引入应用代码骨架。约束来自 README v1.2 的评审结论，schema 必须与之一致，不能在实现时"顺手简化"。

关键约束：

- MySQL 8.0.31，字符集 utf8mb4，`sql_mode` 含 `STRICT_TRANS_TABLES` 与 `ONLY_FULL_GROUP_BY`
- `ngram_token_size` 默认为 2，满足中文全文索引的分词粒度
- 关键词召回由 MySQL FULLTEXT 承担（README §1.4 D1），向量库只存 `chunk_id` + 向量 + 过滤标签
- 权限语义：标签 OR、授权组组间 OR / 组内 AND（README §2.4.1）

## Goals / Non-Goals

**Goals**

- 12 张表的结构与 README §2.8 / §2.9 逐字段对齐，可被代码直接使用
- 关键约束下沉到数据库（CHECK、外键、唯一键），避免仅靠应用层保证
- 迁移脚本可重复执行且版本化，后续变更可追溯

**Non-Goals**

- 不引入 Spring Boot 工程骨架、MyBatis/Flyway 依赖与数据源配置（属后续变更）
- 不实现事务消息生产端/回查端、索引版本切换等运行时逻辑（属后续变更）
- 不做存量数据迁移（本实例此前无业务表）

## Decisions

### D1：chunk_id 用内容寻址而非自增

`chunk_id = UUIDv5(namespace, doc_id + content_hash + occurrence_no)`。

- **替代方案 A**：自增主键。否决——文档重解析会产生全新 ID，重复消费 MQ 事件会产生重复分片，幂等性要靠额外去重表保证。
- **替代方案 B**：仅用 `UUIDv5(doc_id + content_hash)`。否决——同一文档内两段内容完全相同的文本（如重复的页眉、空行块）会碰撞，导致其中一个分片被覆盖丢失。
- **选定的 occurrence_no**：为同一文档内 `content_hash` 相同的分片编号。既有唯一键 `(doc_id, content_hash, occurrence_no)` 兜底，碰撞不可能静默丢片。

代价：`content_hash` 相同但切分边界变化时，chunk_id 不变而内容可能微调——但 `content_hash` 本身即内容指纹，内容变了 hash 就会变，因此该情形不存在。

### D2：权限字段用 JSON 数组而非关联表

`permission_tag` 与 `acl_group` 以 JSON 数组存储在 `doc_info` / `doc_chunk` 上。

- **理由**：Qdrant payload 需要同一份标签数组做 `MatchAny` 前置过滤；用 JSON 可让"写入 MySQL"与"写入向量库 payload"来自同一数据源，避免两套表示漂移。
- **代价**：无法直接对 JSON 数组建索引做 `IN` 查询。回表阶段的权限校验改用 `JSON_OVERLAPS(列, JSON_ARRAY(...))`，候选集被 `chunk_id IN (...)` 限定在几十到几百条以内，实测开销可接受。
- **取舍**：组与用户的映射关系（`acl_user_group`）仍用关系表，因为它是"多对多 + 高频查询"，不适合 JSON。

### D3：权限 AND 语义用授权组承载

README §2.4.1 已定稿：标签一律 OR；需要 AND 的强约束落到授权组上。

- **替代方案**：让 `permission_tag` 表达 AND。否决——Qdrant filter 没有"数组包含全部元素"算子，`MatchAny` 只能是 OR；AND 会使前置过滤放进大量无权分片，回表再全部剔除，top_k 被挤空。故障表现为召回率断崖下跌而非报错，定位成本极高。

### D4：CHECK 约束而非 ENUM

状态类字段用 `VARCHAR + CHECK`，而非 MySQL `ENUM`。

- **理由**：`ENUM` 加值需要 `ALTER TABLE` 并可能锁表重建；状态机演进（如新增 `REBUILDING`）在 V1.1/V1.2 迭代中会频繁发生。`VARCHAR + CHECK` 加值只需放宽 CHECK，代价小得多。
- **代价**：失去 ENUM 的存储紧凑性（每行多几字节）。相对 TEXT 载荷可忽略。

### D5：分片表用 MEDIUMTEXT 而非 TEXT

`chunk_text` 用 `MEDIUMTEXT`（16MB 上限），支持表格专项分块产出的宽表。

- **理由**：`TEXT` 上限 64KB，表格分片在极端情况下可能溢出。`MEDIUMTEXT` 留足余量且 MySQL 对大 TEXT 的行外存储处理成熟。

### D6：外键采用 ON DELETE CASCADE

`doc_chunk.doc_id → doc_info.doc_id`，级联删除。

- **理由**：文档硬删除时分片必须同步消失，否则产生孤儿分片。业务上的软删除走 `status` 而非物理删除，不触发级联。
- **取舍**：级联删除在大批量删除时会持锁。文档硬删是低频管理操作，可接受。

### D7：`cursor` 字段改名为 `progress_cursor`

`cursor` 是 MySQL 保留字（原实现报 ERROR 1064），改名为 `progress_cursor` 保持语义。

### D8：MySQL→MQ 一致性采用 RocketMQ 事务消息，而非 Outbox

原方案用 Outbox（业务表 + 事件表同事务落库 + 自建 Relay 轮询投递）。经评审改为 **RocketMQ 事务消息**，配套 `tx_log` 事务状态表。

**为何改**：

- **投递可靠性由 Broker 承担**，业务侧只需保证「本地事务结论可回查」，省掉自研 Relay 轮询组件与其投递状态机（`status/next_retry_at/retry_count`）；
- 事务消息是 RocketMQ 原生能力，不引入自研组件的长期维护负担；
- 与「不自建消息中间件」的约束一致（§1.3 约束 9）。

**为何仍需 `tx_log` 表**：事务消息的回查（`checkLocalTransaction`）要求给出确定结论，而结论**必须来自持久化状态**——若仅依赖内存中的布尔值，服务重启后回查无从判断，消息会被反复回查直至超过 `transactionCheckMax`（默认 15 次）后被静默丢弃。`tx_log` 与业务写在同一 MySQL 事务内落库，提交即存在且为 `COMMITTED`。

**关键实现约束**：

| 约束 | 原因 |
|---|---|
| 回查必须查**主库** | 从库复制延迟会导致刚提交的事务查不到记录，被误判为 ROLLBACK |
| 查不到记录返回 `UNKNOWN` 而非 `ROLLBACK` | 本地事务可能仍在进行中；武断回滚会造成消息丢失 |
| 延迟重投必须用**普通消息** | 事务消息不支持延时消息与批量消息 |
| 事务消息使用**独立 Producer Group** | 事务消息的 Producer Group 不可与其他类型消息共用 |
| **保留 PENDING 补偿扫描** | `transactionCheckMax` 超限后 Broker 会丢弃消息，扫描是第三道兜底 |

**替代方案**：

- **自研 Outbox**：可靠性可控、消息账本在 MySQL 便于 SQL 审计，但需自建 Relay 与投递状态机，运维面更大；已评估后否决。
- **纯事务消息不留 `tx_log`**：回查无持久化依据，服务重启即失去判定能力；否决。
- **引入 Elasticsearch 作为 Outbox 的投递侧**：解决消息账本可检索性问题，但引入重组件；当前规模下 `tx_log` 直接 SQL 查询已足够。

### D9：鉴权沿用 Agent 网关既有令牌传递链路

HolaRAG 不自建鉴权体系，接入既有的 DubheHub Agent 网关 + mcp-servers 链路，复用其令牌类型、请求头约定与错误映射。

**令牌链路**：

```
Agent --Bearer{agent-token}[+X-On-Behalf-Of{用户token}]--> 网关
网关 --JWT验签--> --Scope判定--> --凭证注入+即焚--> mcp-servers
mcp-servers --X-MCP-Token + X-User-Id + X-User-Scopes--> RAG 应用
```

**关键区分**：`X-MCP-Token` 是共享凭证，仅证明「请求来自网关」，**不含用户语义**；用户身份由 `X-User-Id` / `X-User-Scopes` 承载，由网关覆盖注入（外部同名头在网关侧失效）。

**替代方案**：

- **RAG 应用自建 OAuth2/JWT Resource Server 独立签发用户 token**：否决——与网关体系并行会导致两套令牌、两套密钥、两种信任根，长期运维成本高且易出现权限口径不一致。
- **把用户身份作为 MCP 工具入参**（如现有 `get_right_list(userId)` 的形态）：否决——入参可被调用方任意指定，等于自证身份，行级权限即刻失效。身份维度必须走请求头；工具入参只承载**资源维度**参数（如 `biz_domain`），供 scope 模板占位符使用。
- **仅校验 `X-MCP-Token` 即认为鉴权完成**：否决——共享凭证对所有调用方相同，无法区分用户，§2.4.1 的行级权限模型无处落地。

**已知现状缺口**：mcp-servers 现有的 RAG 工具未接收任何用户身份（工具参数仅 `query/topK/docGroup`），故当前为全体用户共享可见域。HolaRAG 接入时必须补齐身份透传（WebClient 拦截器统一注入身份头），并新增 `GatewayIdentityResolver` 完成「身份头 → 查 `acl_user_group` → 计算可见范围」。

## Risks / Trade-offs

- **[InnoDB FTS 相关度在小语料下恒为 0]** → 单文档时 `MATCH ... AGAINST` 得分为 0 是 IDF 的正常表现，多文档语料下得分恢复且有区分度（实测 0.475 vs 1.466）。golden-set 必须用足量真实语料构建，否则会误判关键词通路无效。
- **[单字中文查询不命中]** → ngram 最小 2 字，`MATCH ... AGAINST('混')` 实测 0 命中。调用方须在服务层识别单字 query 并降级为纯向量通路，README §7.6 已定义该行为。
- **[JSON 数组无索引]** → 回表权限校验走 `JSON_OVERLAPS`，候选集小则开销可接受；若后续 chunk 量级导致回表变慢，需为权限维度引入冗余的物化列或独立关联表，届时以新迁移脚本演进，不改本版结构。
- **[权限表无历史数据]** → `acl_group` / `acl_user_group` / `audit_query_log` 一旦上线即无法补齐历史，故本变更一次性建全 V1.0 必需表。
- **[未引入 Flyway 依赖]** → 迁移脚本按 Flyway 命名约定组织（`V<版本>__<描述>.sql`），但当前仅以 `mysql <` 方式手工应用。后续引入 `flyway-core` 后可直接接管，脚本无需改名。已应用的这 4 个版本需要通过 `flyway baselineOnMigrate` 或 `baseline()` 处理，避免重复执行。
- **[`sql_mode` 含 `STRICT_TRANS_TABLES`]** → 长度超限等写入会直接报错而非截断，这是期望行为；应用侧须在写入前校验 `heading_path` 等字段长度。
- **[事务回查次数耗尽导致消息被丢弃]** → `transactionCheckMax` 默认 15 次、`transactionCheckInterval` 默认 60s，超限后 Broker 丢弃半消息且不通知业务方。缓解：回查查主库、查不到返回 UNKNOWN 尽量避免误判；叠加 PENDING 补偿扫描作为第三道兜底；新增 `rag.tx.check_count` 与 `rag.tx.check_timeout` 指标告警。
- **[事务消息不支持延时消息与批量消息]** → §7.2 要求的消费失败延迟重投改用普通消息实现，重投幂等由 `mq_idempotent` + `tx_log` 唯一键保证。
- **[`tx_log` 表持续增长]** → 事务日志无需长期保留（回查窗口最长约 15 分钟），可按 `created_at` 定期归档或清理。需在运维变更中定义保留期（建议 7 天）。
- **[身份头缺失时静默降级为全库检索]** → 鉴权失败**绝不降级为放行**：身份头缺失或 `X-MCP-Token` 校验失败一律 401，不进入检索链路。已在降级矩阵中单列该项。
- **[标准 `/mcp` 端点无网关身份头]** → 该端点仅用于本地调试与第三方标准客户端，默认按受限模式拒绝，由配置显式放开；生产主链路走网关直连端点。
- **[scope 字符串被直接用于权限判定]** → 保持与 DubheHub 一致：scope 只作可见范围的输入，RAG 应用仍须查 `acl_user_group` 求交集，避免网关与 RAG 两处权限口径漂移。

## Migration Plan

1. 迁移脚本置于 `src/main/resources/db/migration/`，按 `V1`（核心）/ `V2`（权限审计）/ `V3`（事务消息与 MQ）/ `V4`（运维治理）四段划分，与 README §5 的版本边界对应。
2. 每个脚本内使用 `CREATE TABLE IF NOT EXISTS`，可重复执行。
3. 已在本机 `hola_rag` 实例应用并验证，验证后测试数据已清空，12 张表均为空表。
4. **Outbox → 事务消息的表结构切换**：`outbox_event` 已 DROP，`tx_log` 已建；同时为 `doc_info` 补 `idx_doc_info_status_updated (status, updated_at)` 以支撑 PENDING 补偿扫描。
5. **回滚策略**：本变更全部为新建表且实例此前无业务数据，回滚等价于 `DROP TABLE`。生产环境若已有数据，则不应回滚本迁移，而应以前向迁移修正。

## Open Questions

- 权限过滤在 chunk 量级达到百万后，`JSON_OVERLAPS` 是否仍能满足回表时延预算——需 §7.4 压测结果确定，届时可能引入物化权限列。
- `audit_query_log` 需保留 ≥ 180 天，是否按 `created_at` 做分区表以控制清理成本——待实际数据量确定。
- `tx_log` 的保留期与归档策略——需生产数据量确定后定（建议 7 天，超出回查窗口即可清理）。

