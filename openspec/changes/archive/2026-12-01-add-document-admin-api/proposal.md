# Proposal

## Why

RAG 引擎从 `mcp-servers` 迁到 HolaRAG 时，原 `mcp-servers` 的知识库管理接口
（`KbDocAdminController`，基址 `/rag/admin`，9 个端点）随 RAG 代码一并被删除，
但**管理面能力没有落到 HolaRAG**——现存的只有 `POST /api/v1/documents`（上传）与
`GET /api/v1/documents/{docId}`（状态查询）两个端点。

结果是 chatte 的知识库管理后台失去了列表、检索、详情、编辑、软删、恢复、
重建索引这 7 项能力，且**删除这一动作目前没有任何等价替代**：HolaRAG 侧
既不能删文档，也不能把误删的文档捞回来。

## What Changes

- **新增知识库管理面 REST**（基址 `/api/v1/admin/documents`），6 个端点：
  分页列表、详情、编辑、软删、恢复、重建索引。
  与既有 `/api/v1/documents`（上传 / 状态查询）并存，**既有接口路径与返回结构不变**。
- **列表与详情按可见范围收窄**：查询结果限定在调用方租户与可见业务域内，
  越权文档一律表现为「不存在」，不泄露其存在性。
- **写操作需要显式功能授权**：管理写操作要求网关注入的 scope 中含
  `kb:{业务域}:write`；读取不要求该 scope（读取范围由授权映射推导），
  读写授权口径不同是刻意的——读取受数据权限约束，写入额外要一次显式授予。
- **软删走 RocketMQ 事务消息**：删除请求在同一 MySQL 事务内写
  `doc_info.status=DELETED`、把该文档全部分片置 `DELETED`、写 `tx_log`，
  并投递 `operation=DELETE` 的事务消息；消费端据此清理关键词索引与向量索引。
  与 README §2.5.2 的删除流程一致。
- **恢复 / 重建索引 / 编辑统一走「版本递增 + 重新入库」**：
  三者都把文档推进到新版本并重跑解析→切分→索引，
  从而让权限字段、索引内容与权威源重新对齐；**不新造第二条入库通路**。
- **`doc_info` 增加 `title` 列**（迁移 V7）：上传时由文件名推导，
  管理面列表与标题检索依赖它。
- **修正分片「重新生效」语义**：同一文档被重新入库时，
  内容寻址命中的既有分片行必须被置回 `ACTIVE`；
  否则软删后恢复会留下「文档 ACTIVE、分片 DELETED」的空洞——表现为搜不到而非报错。
- **索引侧删除前以权威源为准**：删除事件落地前先看该分片在权威源中的状态，
  分片已重新生效则不删，避免过期删除事件把恢复后的内容从索引里抹掉。

> **无破坏性变更**：既有端点路径、请求/响应结构与既有表结构均不变；
> `doc_info` 只增列不删列，既有行以空标题兼容。

## Capabilities

### New Capabilities

- `document-admin-api`: 知识库管理面 REST 契约——列表/详情/编辑/软删/恢复/重建索引
  的可见范围收窄、授权口径、状态语义与错误语义。

### Modified Capabilities

- `document-metadata-storage`: 文档主表新增 `title` 列（管理面展示与标题检索的载体）。
- `document-ingest-pipeline`: 分片重新入库时重新生效；删除事件触发整文档索引清理。
- `mq-ingestion`: 区分「删除事件」与「已删除文档的写入事件」——
  前者必须被处理以清理索引，后者仍按过期事件丢弃。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-core/admin` | 管理面持久化（列表/详情/更新/软删/恢复/分片统计） |
| `rag-web/admin` | 管理面编排、HTTP 控制器、请求/响应模型、写操作授权判定 |

**改动代码**

- `rag-web/ingest/DocumentChangeHandler`：按事件操作类型分流（写入 / 删除）。
- `rag-web/consumer/DocumentIndexConsumer`：删除前校验权威源分片状态。
- `rag-core/ingest/JdbcChunkStore`：重新入库时分片行置回 `ACTIVE`。
- `rag-core/ingest/DocumentMetadataRepository`：插入与更新文档主表时维护 `title`。
- `rag-web/ingest/DocumentUploadService`：上传时推导标题。
- `rag-web/config/IngestConfig`：装配管理面 Bean。
- `rag-web/src/main/resources/db/migration/V7__document_title.sql`：新增 `title` 列。
- `README.md` §2.1 / §2.5.2 / §7.1.1：补录管理面契约与 scope 约定。

**外部依赖（不在本仓库，需另行处理）**

- **DubheHub 网关需注入 `X-User-Scopes`**（形如 `kb:{业务域}:write`）。
  当前网关未注入功能 scope，管理写操作在网关补齐前会一律 403——
  这是刻意的 fail-safe：缺授权即拒绝，不降级为匿名可写。
  `mcp-servers` 侧的身份头透传已就绪，无需改动。

**依赖与数据**

- 不引入新三方库。
- 不新增表；`doc_info` 增 1 列（`VARCHAR(255) NOT NULL DEFAULT ''`）。

**明确不在本变更范围**

1. **网页抓取入库、粘贴文本新增**——属于写入通路的扩展，另起变更；
2. **文档版本历史与回滚**——README §7.5 第 3 项；
3. **失败任务列表与批量重试**——README §7.5 第 5 项；
4. **DubheHub 网关侧的 scope 注入配置**——网关仓库范围。
