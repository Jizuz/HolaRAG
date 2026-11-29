# Proposal

## Why

解析与切分内核（`add-document-parsing-and-chunking`）已落地，但**没有任何入口能触发它**：`doc_chunk` 表恒为空，`/retrieve` 无数据可召回。同时 README §7.1.1 规定的 **P0 网关身份鉴权至今没有一行代码**——`mcp.gateway-auth` 配置项存在却无人消费，接口一旦对外开放即等于越权读取全量知识库。

两者必须同批交付：上传接口是写入的咽喉，鉴权是它的闸门，缺一不可上线。

## What Changes

- **新增 HTTP 上传接口** `POST /api/v1/documents`（multipart）：入参含文件、业务域、权限标签、授权组；先过 `UploadGuard`（大小/扩展名/魔数/伪装检测），再在同一 MySQL 事务内写 `doc_info(PENDING)`、`version+1` 与 `tx_log(COMMITTED)`，并投递 RocketMQ 事务消息；接口立即返回 202 与 `docId`，不阻塞在解析上。
- **新增网关身份鉴权**：按 DubheHub Agent 网关与 mcp-servers 的既有契约实现——`X-MCP-Token` 校验网关来源（配置为空时 fail-safe 全拒）、`X-User-Id` / `X-User-Scopes` 解析最终用户身份；身份缺失即 401，**不降级为全库访问**。权限范围由服务端查 `acl_user_group` / `acl_group` 得出，接口不接收客户端传入的权限标签作为可信输入。
- **新增事件驱动的异步入库流水线**：消费文档变更事件 → 在 `ingestExecutor` 独立线程池执行解析 → 切分 → 写 `doc_chunk`（`vector_indexed=0`）→ 逐分片投递索引事件 → `DocumentIndexConsumer` 写 ES 与向量库。
- **旧版本分片失效**：文档内容变更后，同 `doc_id` 下 `version` 更小的分片置 `DELETED` 并从索引侧删除，避免用户召回已删除的旧内容（README §2.5.1 标为 V1.0 必修项）。
- **补齐授权组的作用域列**（迁移 `V6__acl_group_scope_columns.sql`）：`acl_group` 此前只有 `group_id` / `group_name` / `tenant_id`，**没有「组 → 业务域 / 权限标签」的映射**，导致「查 `acl_user_group` 求交集」没有可交集的对象、权限标签只能硬编码或退化为空。本次为 `acl_group` 增加 `biz_domain` 与 `permission_tag` 两列（均可空，既有行不受影响），使可见范围完全由数据推导。
- **README 同步**：§2.5.1 / §3.1 的写入流程图改为「上传即返回、解析异步化」，并补录鉴权实现说明。

> **无破坏性变更**：既有表结构、既有接口、既有能力规格均不变。

## Capabilities

### New Capabilities

- `document-upload-api`: 文档上传 HTTP 接口的契约——入参、校验顺序、鉴权前置、响应与错误语义、幂等保证。
- `gateway-identity`: Agent 网关令牌传递与身份解析契约——网关凭证校验、身份头信任边界、可见范围计算、拒绝语义。
- `document-ingest-pipeline`: 事件驱动的异步解析入库流水线契约——事件到分片的推进、跨实例幂等、失败重试与状态语义、旧版本分片失效。

### Modified Capabilities

无。既有 `document-parsing` / `document-chunking` / `ingest-security` / `mq-ingestion` / `access-control-storage` 的要求均不变——本变更是新增入口与流水线，复用既有能力而非改变其可观测行为。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-core/auth` | `GatewayIdentity`（身份载体）、`GatewayIdentityResolver`（身份 → 可见范围）、`AclRepository`（`acl_user_group` / `acl_group` 查询） |
| `rag-web/security` | `GatewayAuthFilter`（`X-MCP-Token` + 身份头校验）、`GatewayAuthProperties` |
| `rag-web/controller` | `DocumentUploadController`（`POST /api/v1/documents`）、请求/响应 DTO、全局异常映射 |
| `rag-web/ingest` | `DocumentUploadService`（校验 → 落库 → 事务消息）、`DocumentChangeConsumer`（消费 → 投 `ingestExecutor`）、`ChunkIndexEventPublisher`（分片索引事件） |
| `rag-core/chunk` | 旧版本分片失效（`status=DELETED` + 索引侧删除）的仓储方法 |
| `rag-core/auth` | `AclRepository` / `JdbcAclRepository`（读 `acl_user_group` / `acl_group`） |

**改动代码**

- `rag-web`：新增 Bean 装配（`GatewayAuthConfig`、`IngestPipelineConfig`）；`application.yml` 增加 `mcp.gateway-auth` 细粒度配置与 `rag.ingest` 索引主题；`DocumentIndexConsumer` 改由流水线投递的分片事件驱动。
- `rag-mq`：`TxMessageProducer` 支持携带聚合载荷；新增分片索引事件的普通消息发送器（事务消息不支持批量与延时，重投走幂等键）。

**依赖**：不引入新三方库（Spring MVC multipart、Jackson、RocketMQ 客户端已在依赖基线内）。

**数据**：**不新增表**；新增一条迁移 `V6__acl_group_scope_columns.sql`，为 `acl_group` 增加 `biz_domain` 与 `permission_tag` 两列（均可空）——详见上方「补齐授权组的作用域列」。`doc_info.content_hash` 在解析前以固定占位值表示「待解析」，解析成功后回填正文指纹。

**明确不在本变更范围**

1. **上传级去重**（同一文件重复上传）——需要「原始文件字节哈希」这一独立维度，与正文哈希语义不同，应以新增列或独立表落地，不与 `doc_info.content_hash` 混用；
2. **OCR 引擎接入**——扫描件仍按 `PARSE_FAILED`（待 OCR）处理；
3. **Embedding 调用与向量写入**——分片仍以 `vector_indexed=0` 落库，向量写入沿用既有 `DocumentIndexConsumer` 的可插拔缝；
4. **`POST /retrieve` 接口**——检索 HTTP 层与 Qdrant `VectorIndex` 适配器属另一条链路。
