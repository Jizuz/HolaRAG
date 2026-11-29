# Proposal

## Why

HolaRAG 的数据入库链路目前是断的：MQ 事件驱动「解析 → 切分 → 向量化 → 索引」是 README §2.5.1 定稿的主链路，但**解析与切分两个环节在代码中完全不存在**（`rag-core` 现有 `keyword`/`vector`/`retrieval`/`reconcile` 四个包，没有 `Chunker` 实现的影子）。

后果是：即使 ES、RocketMQ、Qdrant、MySQL 都已就位，文档也无法变成可检索的分片——`doc_chunk` 表永远是空的，`/retrieve` 无数据可召回。**切分是整条链路上唯一缺失的中间环节**，不补上，前面所有基础设施都只是空转。

同时，README §7.1 列出的两项入库安全缺口（上传大小/扩展名/魔数校验、网页抓取 SSRF 防护）目前也无实现——它们与解析同处入库入口，天然应一并落地。

## What Changes

- **新增文档解析层（§2.1）**
  - 抽象 `DocumentParser` 接口与解析器注册表，按文档类型路由；解析产物统一为 `ParsedDocument`（正文 + 结构化元数据）；
  - 支持输入源：本地文件上传、MinIO 对象引用、网页 URL；
  - 支持格式：PDF、Word、Markdown、纯文本、Excel/CSV（HTML 经网页抓取路径）；
  - 网页抓取 → 正文提取 → 过滤导航栏/广告/页脚，输出 Markdown；
  - 内容清洗：空白字符标准化、去除页眉页脚、非法字符过滤；
  - 指纹去重：文档级 `content_hash`；
  - 解析失败语义：`doc_info.status=PARSE_FAILED` 并记录原因，**不得写入空分片**。
- **新增可插拔分块框架（§2.2）**
  - `Chunker` 接口（`split` + `getSupportDocType`）与 `ChunkerRegistry` 按 `doc_type` 路由；低置信度文档类型进入待人工标注队列；
  - V1.0 内置两种策略：**Markdown 结构感知分块**（识别标题层级并注入父级 `heading_path`）与**递归字符分块**（通用叙事文本兜底）；
  - 每个分片携带 `chunk_strategy`/`doc_type`/`heading_path`/`tenant_id`/`biz_domain`/`permission_tag`/`acl_group`/`content_hash`；
  - `chunk_id` 按 §2.3.2 内容寻址派生（`UUIDv5(doc_id + content_hash + occurrence_no)`），保证重复解析幂等、相同内容不丢片。
- **新增入库安全约束（§7.1）**
  - 上传：单文件大小上限、扩展名白名单、**魔数校验**（不信任扩展名）；
  - 网页抓取 SSRF 防护：协议白名单、解析后 IP 校验（禁内网/回环/元数据地址）、重定向次数限制、DNS rebinding 防护、抓取大小与超时上限。
- **依赖新增**：`tika-core` + `tika-parsers-standard-package`（多格式统一解析）、`jsoup`（网页正文提取，与 mcp-servers 对齐）。
- **README 同步**：§2.1/§2.2 实现说明补充、§5 V1.0 清单第 2/3/12 项状态更新、§7.1 安全项实现说明。

## Capabilities

### New Capabilities

- `document-parsing`：多格式文档解析与网页抓取、正文清洗、文档级指纹去重、解析失败的权威语义（失败即 `PARSE_FAILED`，不产生空分片）。
- `document-chunking`：可插拔分块框架、按文档类型路由的策略注册、内置 Markdown 结构感知与递归字符兜底策略、分片元数据与内容寻址标识。
- `ingest-security`：入库入口的安全约束——上传文件的大小/类型/内容校验，以及网页抓取的 SSRF 防护。

### Modified Capabilities

无。`init-mysql-schema` 与 `adopt-es-bm25-and-springboot-runtime` 两个变更已完成但尚未归档，其能力尚未进入 `openspec/specs/`，故本变更以新增能力描述。两者的衔接事项记于 `design.md` 与 `tasks.md`。

## Impact

- **代码**：新增 `rag-core` 的 `parsing` 与 `chunking` 两个包；`rag-web` 侧新增上传入口与解析编排装配。现有 `rag-core/chunk/ChunkRecord.java`（回表模型）与 `rag-core/auth/Visibility.java`（可见范围）在本变更中被复用并扩展。
- **数据库**：不新增表。分片落 `doc_chunk`（字段已就绪：`chunk_strategy`/`doc_type`/`heading_path`/`content_hash`/`occurrence_no`/`vector_indexed`/`status`）。解析失败的文档状态复用 `doc_info.status=PARSE_FAILED`。
- **外部依赖**：新增 `tika-core`、`tika-parsers-standard-package`、`jsoup`——本地 Maven 仓库**未缓存，需联网下载**（jsoup 已缓存）。
- **既有行为**：无破坏性变更。`doc_chunk` 的写入方从"无"变为"有"，不触及既有表结构与索引。
- **依赖外部服务**：无新增中间件（OCR 引擎不在本变更范围）。
- **风险**：Tika 解析大文件耗时与内存占用需限制（流式 + 页数/单元格上限），否则会拖垮在线检索线程——见 `design.md`。

