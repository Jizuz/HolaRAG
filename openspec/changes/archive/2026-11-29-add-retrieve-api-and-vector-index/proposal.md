# Proposal

## Why

写入侧闭环已经打通（上传 → 解析 → 切分 → 落库 → 索引事件），但**检索侧仍缺最后一环**：
`VectorIndex` 只有接口没有实现（无 Qdrant 适配器），`/retrieve` 接口不存在，
`ChunkRecord` 定义了却无人回表——结果是**数据进得来、召不回去**。

同时 §7.1 的检索审计（`audit_query_log` 表已建、始终为空）也悬空：
没有检索接口就没有可审计的检索行为。

## What Changes

- **新增 Qdrant 稠密向量适配器**：补齐 `VectorIndex` 的写入、召回与删除能力，
  过滤语义与关键词通路**严格同构**（数组字段一律「任一命中」，禁止 AND 语义）。
- **新增权限过滤构造器**：把服务端解析出的可见范围翻译成两路共用的过滤条件，
  杜绝「一路漏过滤」把无权分片放进候选池。
- **新增 MySQL 回表校验**：召回到的 chunk_id 回权威源核对状态、版本与权限，
  不合法的一律剔除；**最终返回内容只来自 MySQL**。
- **新增 `POST /api/v1/retrieve` 接口**：沿用既有网关鉴权与可见范围；
  单路不可用时按既定降级矩阵降级并在响应中标注 `mode` 与 `degraded`。
- **新增检索审计写入**：每次检索写 `audit_query_log`（召回/过滤明细、耗时、降级标记）。
- **Embedding 调用接入位**：以可插拔的 HTTP 提供者对接内网 Embedding 服务；
  服务不可用时向量通路降级，关键词通路继续服务。
- **README 同步**：补录检索侧实现说明与部署依赖（Qdrant / Embedding 服务）。

> **无破坏性变更**：既有表结构、既有接口、既有能力规格均不变。

## Capabilities

### New Capabilities

- `vector-index`: 稠密向量索引契约——分片向量的写入、召回、删除与 collection 管理，
  以及与关键词通路同构的过滤语义。
- `retrieval-api`: 检索 HTTP 接口契约——请求与响应形态、权限过滤与回表校验、
  降级语义与检索审计。

### Modified Capabilities

无。既有 `keyword-retrieval` / `mq-ingestion` / `document-metadata-storage` / `gateway-identity`
的要求均不变——本变更补齐向量通路与检索入口，复用既有能力。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-core/vector` | `QdrantVectorIndex`（Qdrant 适配器）、`VectorPoint`（写入载荷）、`VectorIndex` 接口补齐写入/删除 |
| `rag-core/retrieval` | `VisibilityFilterFactory`（可见范围 → 两路同构过滤条件）、`RetrievalService`（召回 → 回表 → 校验） |
| `rag-core/chunk` | `ChunkRepository`（按 chunk_id 回表，含状态/版本/权限字段） |
| `rag-web/controller` | `RetrieveController`（`POST /api/v1/retrieve`）、请求/响应 DTO |
| `rag-web/audit` | `AuditRepository`（写 `audit_query_log`） |
| `rag-web/embedding` | `HttpEmbeddingProvider`（对接内网 Embedding 服务） |

**改动代码**

- `rag-web`：新增 `RetrievalConfig` 装配；`application.yml` 增加 `qdrant` 检索参数、
  `embedding` 服务地址与 `retrieval` 参数（topK 上限、审计开关）。
- `rag-core/vector/VectorIndex`：接口补齐 `upsertBatch` / `deleteByIds` / `ensureCollection`。

**依赖**：**不引入新三方库**——Qdrant 走其 REST API（复用既有 Apache HttpClient），
Embedding 走 HTTP。若后续换用官方 gRPC 客户端，只影响适配器内部实现。

**数据**：不新增表、不新增列。检索审计复用既有 `audit_query_log`。

**明确不在本变更范围**

1. **重排（Cross-Encoder）**——独立服务 + 配置开关，属另一条链路（README §5 V1.1）；
2. **Embedding 模型服务本身**——本变更只接入调用位，服务不可用时按降级矩阵处理；
3. **向量全量重建与对账**——属 V1.2 运维能力（README §7.5）。
