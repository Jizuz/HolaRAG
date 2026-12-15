# HolaRAG · RAG 引擎

> **文档版本**：v2.0（2026-12-16 全量重写）。按「功能定位 → 系统组成 → 设计特性 → 流程细节 → 对接方式 → 启动方式 → 注意点 → 不足与演进」组织，内容对齐 main 分支**当前已落地的代码**（OpenSpec 已归档 13 个变更，进行中：`add-embedding-failover`）。
>
> **技术基线**：Java 17 · Spring Boot 3.3.4 · Spring Cloud Alibaba 2023.0.1.0 · MySQL 8.0（Flyway 迁移）· Qdrant（稠密向量）· Elasticsearch 8（BM25 + IK 中文分词）· RocketMQ 5（gRPC 客户端 + Proxy）· MinIO（对象存储）· Resilience4j（韧性）· ShedLock（分布式任务互斥）
>
> **核心原则**：**MySQL 是权威源，Qdrant / Elasticsearch 是可重建的派生索引缝，mcp-servers 是轻量包装层，RAG 引擎独立部署。**

<!-- platform-doc:begin -->
> 📐 **平台定位**：平台的**检索引擎**——MySQL 权威源 + Qdrant 稠密 / ES BM25 关键词**双路召回** + 应用层 RRF 融合 + 权限模型 + 检索审计；经 mcp-servers 薄层对上层暴露，**知识库管理面由网关 R26 直达本服务**。
> 🧭 **上下游**：上游 = mcp-servers `:6400`（检索）/ Chatte `:6173`（管理面，经网关 R26）→ **本应用** → Qdrant `:6333` / ES `:9200` / MySQL `:3306` / RocketMQ `:9876`
> 🔌 **端口**：`:6300`（Nacos `rag-web`）｜ RocketMQ proxy `:8876` · MinIO `:9000`
> 📖 **平台全景**：[《万能医疗》· 平台技术架构总览](docs/万能医疗.md) ｜ 本应用：[§7 HolaRAG · RAG 引擎](docs/万能医疗.md#sec-holarag) ｜ [§2 端到端主流程](docs/万能医疗.md#sec-flows) ｜ [§9.2 权限模型](docs/万能医疗.md#sec-authz) ｜ [§13.1 端口表](docs/万能医疗.md#sec-ports)
> 🔗 **副本说明**：本仓 `docs/万能医疗.md` 为**同步副本**（唯一真源 `/Users/jizuz/WorkSpace/AI/万能医疗.md`，由 `AI/scripts/sync_platform_doc.py` 分发）——**请勿手改**，改动请改主文档后重新同步。
<!-- platform-doc:end -->

## 检索契约一屏速览

```
POST /api/v1/retrieve        {"query": "...", "topK": 10, "bizDomain": "cardiology"}
  ├─ 鉴权三道闸门：X-MCP-Token（网关共享凭证）→ X-User-Id（最终用户）→ X-User-Scopes（功能 scope）
  ├─ 身份解析：授权组映射推导可见范围（租户/业务域/权限标签/授权组）；scope 与请求 bizDomain 只能收窄
  ├─ 双路召回：Qdrant 稠密向量（通道容灾链） ∥ ES BM25，两路共用同一份权限过滤（同构）
  ├─ RRF 融合：score(d) = Σ 1/(60 + rank)，取 topK
  ├─ MySQL 回表校验：状态 ACTIVE / 版本一致 / 租户 / 业务域 / 权限标签 OR / 授权组 —— 不可跳过
  └─ 响应：{"chunks":[{chunkId,docId,content,headingPath,score}], "mode":"BOTH|VECTOR_ONLY|KEYWORD_ONLY|NONE",
            "degraded":false, "vectorSource":"dashscope|ollama"}   ← 检索审计异步落 audit_query_log
```

## 目录

| 章节 | 内容 |
|---|---|
| [§1 功能定位](#1-功能定位) | 引擎是什么、在平台里处在哪、谁在调用它 |
| [§2 系统组成与分层架构](#2-系统组成与分层架构) | 七个组成部分、四个 Maven 模块、分层架构图（原图保留） |
| [§3 设计特性](#3-设计特性) | 权威源与派生索引、四层权限、三层一致性、依赖韧性、多实例约束 |
| [§4 核心流程细节](#4-核心流程细节) | 写入 / 检索 / 管理面 / 兜底任务 / 数据模型（含多张流程图） |
| [§5 对接方式](#5-对接方式) | 调用拓扑、身份契约、API 清单、错误码语义、curl 示例 |
| [§6 启动方式](#6-启动方式) | 依赖清单、RocketMQ 主题、ES+IK、构建启动验证、多实例部署 |
| [§7 注意点](#7-注意点) | 部署硬性检查项、已知工程坑速查、检索铁律、安全红线 |
| [§8 不足与演进方向](#8-不足与演进方向) | 当前已知限制与后续演进路线 |

---

## 1. 功能定位

### 1.1 一句话定位

> HolaRAG 是「万能医疗」平台的**知识检索引擎（RAG）**：把知识内容（文件上传 / 网页抓取 / 粘贴文本）变成**可检索的分片**（解析 → 清洗 → 分块 → 双索引），并以**双路混合检索 + RRF 融合 + 权威源回表**服务每一次召回——行级权限由服务端裁决，检索与管理操作全程留痕。

它只做三件事：

| 能力面 | 性质 | 说明 | 入口 |
|---|---|---|---|
| **检索面** | 读 | 双路召回 + 权限过滤 + RRF 融合 + 回表校验 + 审计 | `POST /api/v1/retrieve` |
| **写入面** | 增 | 三条写入口共用一道写入闸门，事务消息驱动的异步入库流水线 | `POST /api/v1/documents`（上传）/ `/crawl`（抓取）/ `/text`（文本）/ `/status/{docId}` |
| **管理面** | 增删改查 | 知识库后台：分页 / 详情 / 编辑 / 软删 / 恢复 / 重建索引 | `/api/v1/admin/documents/**`、`/api/v1/admin/acl-context` |

它**不做**（职责边界，对应 §2.4 分层图）：

- 对话、编排、Agent 逻辑 —— **YiBot** 的职责；
- MCP 工具协议适配（YiBot 工具形态 ↔ HTTP）—— **mcp-servers** 的职责；
- 用户认证、JWT 签发与路由鉴权 —— **user-center / DubheHub 网关** 的职责；
- 对话大模型调用 —— **DubheHub llm-proxy** 的职责（本引擎只调 Embedding 模型，不调生成模型）。


### 1.2 在平台中的位置

```mermaid
flowchart LR
    subgraph FRONT["用户层"]
        Chatte["Chatte :6173<br/>问诊前端 + 知识库管理后台"]
        User(("用户"))
    end
    subgraph BIZ["业务层"]
        YiBot["YiBot :6500<br/>多 Agent 问诊编排"]
        Mcp["mcp-servers :6400<br/>MCP 工具薄层<br/>(search_knowledge_base)"]
    end
    subgraph GATEWAY["接入层"]
        GW["DubheHub 网关 :6080<br/>JWT 验签 → scope 校验 → 注入身份头<br/>R26: /rag/api/* → 引擎 /api/*"]
    end
    subgraph ENGINE["本应用"]
        RAG["HolaRAG :6300<br/>检索 + 写入 + 知识库管理"]
    end
    subgraph STORE["数据与中间件"]
        MySQL[("MySQL :3306<br/>hola_rag 权威源")]
        Qdrant[("Qdrant :6333<br/>稠密向量 · 按通道分集合")]
        ES[("Elasticsearch :9200<br/>BM25 + IK 分词")]
        MQ[("RocketMQ Proxy :8876<br/>事务消息 + 普通消息")]
        MinIO[("MinIO :9000<br/>原始文件")]
    end

    User --> Chatte
    Chatte -- "知识库管理 / 上传" --> GW
    GW -- "R26 直达: /api/v1/admin/** /api/v1/documents*" --> RAG
    Chatte -- "问诊对话" --> GW
    GW -- "对话流量" --> YiBot
    YiBot -- "工具调用" --> Mcp
    Mcp -- "POST /api/v1/retrieve<br/>X-MCP-Token + X-User-Id/Scopes" --> RAG
    RAG --> MySQL
    RAG --> Qdrant
    RAG --> ES
    RAG --> MQ
    RAG --> MinIO
```

要点：

- **两条流量通道**：检索流量走「YiBot 工具 → mcp-servers 薄层 → 引擎」；管理面与写入流量走「Chatte → DubheHub 网关 R26 → 引擎」。两条通道都携带**网关共享凭证 `X-MCP-Token`** 与**最终用户身份头**（由可信上游注入并覆盖外部同名头，伪造无效）。
- **引擎不直接面向用户**：所有外部请求都必须先经过可信上游（网关 / mcp-servers），引擎只信任这些注入的身份头。

### 1.3 上下游与流量入口明细

| 方向 | 对端 | 路径与语义 |
|---|---|---|
| 上游·检索 | mcp-servers `:6400` | `POST /api/v1/retrieve`；透传 `X-User-Id` / `X-User-Scopes`，附带 `X-App-Id`（审计字段，可选） |
| 上游·管理/写入 | DubheHub 网关 `:6080` | R26：`/rag/api/*` → 引擎 `/api/*`；网关 auth 模式验签后注入身份头，写操作要求 `kb:{域}:write` scope |
| 下游·数据 | MySQL / Qdrant / ES / MinIO | JDBC（权威源）/ REST（向量）/ Java Client（关键词）/ S3（原始文件） |
| 下游·事件 | RocketMQ Proxy `:8876` | gRPC；`hola_rag_doc_change`（事务消息）+ `hola_rag_chunk_index`（普通消息），见 §4.1 |


---

## 2. 系统组成与分层架构

### 2.1 系统组成（七个组成部分）

| # | 组件 | 端口 / 位置 | 角色与说明 |
|---|---|---|---|
| 1 | **hola-rag（本仓）** | `:6300` | Spring Boot 应用：检索引擎 + 知识库管理面 + 写入流水线，独立部署，Nacos 注册（服务名 `hola-rag`） |
| 2 | mcp-servers | `:6400` | MCP 协议适配薄层（独立仓库）：把 YiBot 的 `search_knowledge_base` 工具转发到本引擎 `/api/v1/retrieve` |
| 3 | MySQL `hola_rag` | `:3306` | **权威数据源**：文档 / 分片 / 授权组映射 / 审计 / 事务日志 / 分布式锁，表结构由 Flyway 管理 |
| 4 | Qdrant | `:6333` | 稠密向量召回（`VectorIndex` 抽象，可替换实现）；**每个 embedding 通道一个独立 collection** |
| 5 | Elasticsearch | `:9200` | 关键词召回（BM25 + IK 分词），索引名 `hola_rag_chunk`；无 IK 插件时自降级 smartcn / standard |
| 6 | RocketMQ 5 | Proxy `:8876` | 异步解耦通道：`hola_rag_doc_change`（**TRANSACTION 类型**）+ `hola_rag_chunk_index`（普通） |
| 7 | MinIO | `:9000` | 原始文件对象存储（bucket `hola-rag`），MySQL 只存 object key；本地开发可切 `local` 文件存储 |

### 2.2 工程形态（Maven 多模块）

```mermaid
flowchart TD
    Root["hola-rag（父 POM）"]
    Root --> Common["common"]
    Root --> Core["rag-core"]
    Root --> Mq["rag-mq"]
    Root --> Web["rag-web（可执行启动模块）"]
    Core --> Common
    Mq --> Common
    Web --> Core
    Web --> Mq
```

| 模块 | artifactId | 职责 |
|---|---|---|
| `common` | `hola-rag-common` | 跨模块公共契约（如 `DocumentOperation` 枚举：UPSERT / DELETE） |
| `rag-core` | `hola-rag-core` | **领域核心（不依赖 Web 容器）**：`parsing`（Tika/jsoup 解析、清洗、SSRF/上传护栏）、`chunking`（分块策略注册表、内容寻址标识）、`vector`（通道、嵌入、Qdrant 索引）、`keyword`（ES 索引管理与 BM25 查询）、`retrieval`（双路编排、RRF、回表）、`auth`（身份解析、可见范围、ACL 仓储）、`ingest`（入库服务、分片生命周期）、`admin`/`reconcile`（对账） |
| `rag-mq` | `hola-rag-mq` | RocketMQ 基础设施：`tx`（事务消息 Producer + `tx_log` 本地事务表）、`consume`（拉取式消费者基类、版本护栏）、`idempotent`（幂等存储）、`producer` |
| `rag-web` | `hola-rag-web` | Spring Boot 启动模块：`controller`（检索/管理面）、`ingest`（三条写入口、写入闸门、事务消息、流水线编排、索引事件消费）、`security`（网关鉴权过滤器）、`consumer`、`audit`、`config`（装配 + Resilience4j）、Flyway 迁移脚本、`application.yml` |

> 依赖方向单向：`rag-web → rag-core → common`、`rag-web → rag-mq → common`。核心领域逻辑不依赖 Web 与启动细节，配套 88 个单元测试（rag-core 38 / rag-web 44 / rag-mq 6），重 IO 依赖用 Testcontainers / 可注入接口隔离。

### 2.3 技术栈基线（父 POM 统一管理）

| 组件 | 版本 | 用途 |
|---|---|---|
| Java / Spring Boot | 17 / 3.3.4 | 运行时与 Web 层 |
| Spring Cloud Alibaba | 2023.0.1.0 | Nacos 配置与注册（`optional:nacos:hola-rag.yml`，不可用不阻塞启动） |
| MySQL Connector / Flyway | — | 权威源连接与 schema 迁移（`baseline-on-migrate: false`，不做 baseline 掩盖问题） |
| Apache Tika | 2.9.3 | 文档解析（PDF / Office / 纯文本等） |
| jsoup | 1.18.1 | 网页抓取与 HTML 清洗 |
| Qdrant Java Client | — | 稠密向量 REST 交互 |
| Elasticsearch Java Client | 8.15.x | BM25 关键词索引与查询（IK 分词） |
| RocketMQ gRPC Client | 5.2.x | 事务消息与普通消息（走 Proxy `:8876`） |
| MinIO SDK | 8.5.12 | 对象存储 S3 协议 |
| Resilience4j | 2.1.0 | 熔断 / 重试 / 超时 / 舱壁（每类依赖独立实例，见 §3.5） |
| ShedLock | 6.2.0 | 多实例下定时任务互斥（MySQL `shedlock` 表） |

### 2.4 系统分层架构

（分层架构原图保留如下）

![img.png](img.png)

分层语义与依赖铁律（与上图对应）：

| 层 | 内容 | 关键约束 |
|---|---|---|
| 接入层 | 网关 / mcp-servers | 身份头由可信上游注入并**覆盖**外部同名头；scope 校验发生在网关，**数据可见范围的最终裁决在本引擎** |
| 应用层 | rag-web（Controller / Filter / 审计 / 任务） | 所有 `/api/**` 都过 `GatewayAuthFilter` 三道闸门；探针路径白名单放行 |
| 领域层 | rag-core（无 Web 依赖） | 检索编排 / 权限解析 / 入库领域逻辑；不感知 HTTP 与 MQ 细节 |
| 基础设施层 | rag-mq + 各存储客户端 | Qdrant / ES 是**可替换、可重建**的索引缝；MySQL 唯一权威 |
| 数据层 | MySQL / Qdrant / ES / MinIO / RocketMQ | 派生索引（Qdrant/ES）任何时刻都允许与权威源短暂不一致，但必须有对账兜底（§4.4） |


---

## 3. 设计特性

### 3.1 关键设计决策一览

| # | 决策 | 落点 | 为什么 |
|---|---|---|---|
| 1 | **MySQL 是唯一权威源** | doc_info / doc_chunk 全量正文字段 | 检索结果一律**回表**校验后才返回；向量/关键词库只是「召回候选的来源」，不是真相 |
| 2 | **双路召回 + 应用层 RRF** | Qdrant ∥ ES → `rrfFuse`（k=60） | 单路召回都有盲区（语义漂移 / 术语失配）；融合放在应用层，任一路可降级（§4.2.4） |
| 3 | **行级权限服务端裁决** | 四层模型 + 前置过滤 + 回表双重校验 | 引擎是**数据可见范围的唯一裁决点**，网关 scope / 前端传参都只能收窄、不能扩大（§3.3） |
| 4 | **写入走事务消息异步落库** | `DocumentIngestWriter` → RocketMQ 事务消息 | 接口同步「受理」，重活（解析/切分/索引）异步化；本地事务表保证「入库记录」与「消息」最终一致（§4.1） |
| 5 | **最终一致 + 三层兜底** | 增量（MQ）→ 对账修复（`IndexReconcileTask`，未接定时）→ 全量重建 | 派生索引允许短暂不一致，但必须能自愈（§3.4） |
| 6 | **每类依赖独立韧性实例** | Resilience4j 实例矩阵 | Qdrant 慢 ≠ ES 慢 ≠ Embedding 慢；共享实例会互相污染（§3.5） |
| 7 | **时间预算硬约束** | 检索全链路 800ms 预算 | 预算耗尽即跳过后续通路返回**部分结果**，并发起注定超时的外部调用（§4.2） |
| 8 | **分片内容寻址幂等** | `chunk_id = UUIDv5(doc_id:content_hash:occurrence_no)` | 重复解析不产生重复分片；同文档重复内容靠 occurrence_no 区分不丢片（§4.1.5） |
| 9 | **通道化向量容灾** | embedding 通道链（dashscope → ollama） | 主通道故障自动切换；每个通道独立 collection（向量空间不可比）（§4.2.4） |
| 10 | **审计优先** | `audit_query_log` / 管理操作留痕表 | 审计写失败**不影响主流程**，但不能不记（§4.2.6） |

### 3.2 权威源与派生索引：一切以 MySQL 为准

```mermaid
flowchart LR
    W["写入闸门"] -->|"事务消息"| MySQL[("MySQL 权威源<br/>doc_info / doc_chunk")]
    MySQL -->|"分片索引事件"| V[("Qdrant 派生索引<br/>可整库重建")]
    MySQL -->|"分片索引事件"| K[("ES 派生索引<br/>可整库重建")]
    W -->|"原始字节"| M[("MinIO 原始文件<br/>MySQL 只存 object key")]
    V & K -->|"召回候选（仅 chunkId+分数）"| RRF["RRF 融合"]
    RRF -->|"按 chunkId 批量回表"| MySQL
    MySQL -->|"状态/版本/权限四重校验"| OUT["最终结果"]
```

- **Qdrant / ES 里的数据都是投影**：只存 chunkId + 正文 + 权限四元组（tenant/bizDomain/permissionTags/aclGroups）+ 版本，用于「召回」与「前置过滤」；**最终能否返回由 MySQL 说了算**（§4.2.3）。
- **MinIO 存原始文件字节**，是文件层的权威副本；正文抽取结果落 MySQL（doc_info 抽取正文 + doc_chunk 分片正文）。
- **派生索引可以整体丢弃重建**：全量重建流程见 §4.4；这也是「切模型 / 换向量库」的迁移路径。

### 3.3 权限模型：四层行级过滤 + 双重校验

| 层 | 语义 | 规则 | 漏配后果 |
|---|---|---|---|
| ① 租户 `tenant_id` | **强制隔离，等值匹配** | 取自授权映射（`acl_user_group.tenant_id`），**不采信调用方传参**；跨租户用户必须显式限定租户 | 跨租户数据泄漏 |
| ② 业务域 `biz_domain` | 等值匹配（AND 于①） | 来自授权组携带的业务域集合；scope `kb:{域}:read` 与请求 `bizDomain` 都只是**收窄** | 域间越权 |
| ③ 权限标签 `permission_tags` | **OR** 语义 | 命中任一标签即可见；文档无标签 → 仅靠①②④决定可见性 | —— |
| ④ 授权组 `acl_groups` | **组间 OR、组内 AND** | 组内要求全部标签都满足；与③是「或」的关系 | —— |

**可见范围完全由数据推导**（`GatewayIdentityResolver`）：

1. 用户 → 授权组映射（`acl_user_group`）→ 组携带的业务域与权限标签；
2. `kb:*:read` 通配 = 不收窄；普通 scope 与组域求**交集**（空交集 = 恒不命中，**不降级为全库**）；
3. 无任何授权映射 → 可见范围为空（**恒不命中任何内容**，不报错、不放行）。

**双重校验**：同一份四元组既作为 Qdrant / ES 查询的**前置过滤**（省算力、不占 topK 名额），又在**回表**时逐条校验（防索引脏数据泄漏）。两路过滤条件**必须同构**——任一路漏掉权限过滤都会让无权内容挤占 top_k 名额。

**反模式（一律拒绝）**：

- 信任前端传来的 `tenantId` / `bizDomain` 扩大范围（只能收窄）；
- 权限过滤放在「召回后过滤」（挤占 topK）；
- 用一条通路的结果不做权限过滤、靠另一路补；
- 管理面把「有某域读权限」当「能读该域全部文档」（数据可见范围只认授权组推导）。


### 3.4 一致性模型：最终一致 + 三层兜底

```mermaid
flowchart TD
    L1["第 1 层：增量同步（主路径）<br/>RocketMQ 事务消息 + 分片索引事件<br/>失败不确认 → Broker 自动重投（3 次上限）"]
    L1 -->|"消息丢了 / 重投超限 / 消费一直失败"| L2["第 2 层：兜底补偿 + 对账<br/>PendingCompensationTask（PENDING 滞留重投，每 5 分钟）<br/>VectorChannelBackfillTask（备用通道缺口回填，每 10 分钟）<br/>IndexReconcileTask（权威源 vs ES 对账修复，能力就绪未接定时）"]
    L2 -->|"差异无法自动收敛 / 换模型 / 索引损坏"| L3["第 3 层：全量重建<br/>丢弃派生索引，按权威源整库重建<br/>（rebuild 能力，见 §8）"]
    style L1 fill:#e8f5e9
    style L2 fill:#fff8e1
    style L3 fill:#ffebee
```

一致性语义：

- **写入侧**：`doc_info(PENDING) + tx_log` 与事务消息**同事务**提交——「受理记录」和「后续加工事件」要么都在、要么都不在；
- **消费侧**：写 ES / Qdrant 失败**不确认消息**，Broker 重投；幂等存储 + 版本护栏保证重复消费安全（§4.1.4）；
- **可见性语义**：文档先落库（ACTIVE）再投递索引事件 → 存在**秒级**「已受理但暂不可检索」窗口，这是**设计预期**，不是缺陷；
- **删除语义**：先失效权威源（分片置 DELETED）再发删除事件——反过来会留下「状态 ACTIVE 但索引已删」的空洞，表现为搜不到而非报错。

### 3.5 依赖韧性：每类依赖独立 Resilience4j 实例

| 实例 | 熔断 | 超时 | 重试 | 说明 |
|---|---|---|---|---|
| `embedding`（主通道） | 窗口 20 / 失败率 50% / 开 30s | **150ms** | 2 次（仅传输类异常） | 云端 Embedding；「api-key 被封」「模型名写错」属确定性失败**不重试** |
| `embeddingOllama`（备用） | 最少调用 5 / 慢调用 5s / 开 60s | **3000ms** | **不重试** | 本地推理慢、冷启动可达数秒；阈值单独调避免误熔断 |
| `qdrant` / `qdrantOllama` | 开 15s | **100ms** | — | 向量查询 |
| `keyword` | 开 15s | **200ms** | — | ES BM25 查询 |
| `mysqlLookup` | （`mysql` 实例）开 15s | **150ms** | — | 回表查询 |
| `retrieve` | — | **800ms** | — | 检索全链路预算（TimeLimiter 兜底） |
| `ingest`（舱壁） | — | — | — | 并发 4：入库流水线背压 |
| `webCrawl`（舱壁） | — | — | — | 并发 4：抓取洪峰快速失败（429），与 ingest 分开避免挤占 |

注解嵌套顺序（外→内）：**熔断 → 重试 → 超时 → 舱壁**。重试在超时之外（每次尝试各自受限），熔断在最外层看到「一次逻辑调用」的最终结果。另外 **bulkhead 没有切面**——给它写 aspect-order 会让属性绑定失败、应用起不来。

### 3.6 多实例与水平扩展

| 关注点 | 机制 |
|---|---|
| 服务注册 / 配置 | Nacos（服务名 `hola-rag`，配置 `hola-rag.yml`，`optional:` 前缀保证 Nacos 不可用不阻塞启动） |
| 定时任务互斥 | ShedLock（MySQL `shedlock` 表，锁超时 30 分钟必须大于任务最长执行时间） |
| 对象存储 | **必须切 `minio` 模式**（多实例共享桶）；`local` 模式文件存本机磁盘，多实例各存一份不可用 |
| 消费 | 拉取式消费者 + 幂等存储：多实例重复消费安全；四结局（正常确认 / 过期丢弃 / 死信 / 队列满重投）见 §4.1.4 |
| 无状态 | 实例不持有业务状态（缓存/锁/队列均外置），可任意水平扩容 |
| 日志定位 | 日志 pattern 带 `instance_id` MDC，多实例排查可按实例过滤 |


---

## 4. 核心流程细节

### 4.1 写入链路：三条写入口 → 一道闸门 → 异步流水线

#### 4.1.1 总览

```mermaid
flowchart TD
    subgraph IN["三条写入口（同步受理，均返回 202 + docId + PENDING）"]
        U["POST /api/v1/documents<br/>multipart 文件上传"]
        C["POST /api/v1/documents/crawl<br/>网页抓取（SSRF 护栏 + 舱壁）"]
        T["POST /api/v1/documents/text<br/>粘贴文本"]
    end
    U --> G
    C --> G
    T --> G

    G["DocumentIngestWriter 写入闸门（两段式）<br/>permit：身份 → 可见业务域 → bizDomain 归属校验 → aclGroups 归属校验 → 租户配额（429）<br/>store：MinIO 落原始对象 → 本地事务（doc_info=PENDING + tx_log）→ RocketMQ 事务消息提交"]
    G --> MQ1[("hola_rag_doc_change<br/>TRANSACTION 主题")]
    MQ1 --> H["DocumentChangeHandler（解析消费组）<br/>版本护栏：过期事件丢弃 / 不复活已删除文档<br/>DELETE 标签 → 走删除清理；UPSERT → 投递 ingestExecutor"]
    H --> D["DocumentIngestDispatcher<br/>消费线程不做重活：仅入队专用线程池<br/>队列满 → 不确认消息 → Broker 重投"]
    D --> P["DocumentIngestPipeline（@Bulkhead ingest=4）<br/>① 解析：Tika / jsoup + 清洗（页数/单元格/字节上限）<br/>② 切分：ChunkerRegistry 按 docType 路由，兜底策略兜住一切<br/>③ 落库：分片写 doc_chunk（ACTIVE），文档置 ACTIVE / PARSE_FAILED<br/>④ 旧版本分片失效（先权威源后索引）→ DELETE 事件<br/>⑤ 内容级去重（同租户同 contentHash 跳过索引）<br/>⑥ 新分片投递 ChunkIndexEvent"]
    P --> MQ2[("hola_rag_chunk_index<br/>普通主题")]
    MQ2 --> E["DocumentIndexConsumer（索引消费组）<br/>UPSERT：先写 ES（失败不确认）→ 再写向量库（逐通道 Embedding → 各自 Qdrant collection → 置 vector_indexed）<br/>DELETE：权威源已重新生效则跳过，否则 ES + Qdrant 同删"]

    P -. "PENDING 滞留 >10min" .-> PS["PendingCompensationScanner 兜底重投"]
    E -. "备用通道缺口" .-> BF["VectorChannelBackfillTask 定期回填"]
    E -. "对账" .-> RC["IndexReconcileTask 权威源 vs ES 修复<br/>（未接定时）"]
```

#### 4.1.2 写入闸门（两段式：permit 在前，store 在后）

| 阶段 | 动作 | 失败语义 |
|---|---|---|
| **permit（准入）** | 网关身份 → 可见业务域；`bizDomain` 必须在可见范围内（403）；`aclGroups` 必须属于身份授权组（403）；租户写入配额（默认 10 次/分钟，超限 **429**） | 拒绝发生在**任何网络外呼与落盘之前**（SSRF 面、配额面都不留副作用） |
| **store（落盘）** | 原始文件 → MinIO（local 模式落本地盘）；`doc_info(status=PENDING)` 与 `tx_log` **同事务**写 MySQL；RocketMQ 事务消息提交 | MinIO 失败 → 整体失败（没有孤儿记录）；本地事务失败 → 半消息回滚（不投递） |

上传/抓取/文本三条入口共用这道闸门——**权限与配额语义只有一份实现**，不允许各入口自判。

> 写入不要求 `kb:{域}:write` scope（上传/抓取/文本面向普通用户，可见即准入）；**管理面写操作（编辑/删除/恢复/重建）才要求 `kb:{域}:write`**，由网关在 R26 路由上校验。

#### 4.1.3 事务消息时序（受理与加工解耦）

```mermaid
sequenceDiagram
    participant CL as 客户端（经网关）
    participant W as DocumentIngestWriter
    participant MQ as RocketMQ（事务消息）
    participant DB as MySQL
    participant CON as DocumentChangeHandler

    CL->>W: POST /api/v1/documents（文件/文本）
    W->>W: permit（可见域/授权组归属/配额）
    W->>MQ: 发送半消息（hola_rag_doc_change）
    MQ-->>W: 半消息就绪
    W->>DB: 本地事务：insert doc_info(PENDING) + insert tx_log
    DB-->>W: 提交成功
    W->>MQ: 提交（commit）半消息
    MQ-->>CL: 202 {docId, status=PENDING, version}
    MQ->>CON: 投递消息（异步）
    CON->>CON: 幂等检查 + 版本护栏 + 入队 ingestExecutor
    Note over CON: 加工失败不确认 → Broker 重投；<br/>PENDING 滞留 >10min 由补偿扫描兜底重投
```


#### 4.1.4 消费端：幂等、版本护栏与四种结局

- **幂等存储**（`idempotent_store`）：同一条消息重复投递只执行一次；
- **版本护栏**（`VersionGuard`）：过期事件（携带旧版本号）**直接丢弃**——乱序到达的旧版本不允许覆盖新版本；
- **不复活已删除文档**：文档已软删后到达的旧 UPSERT 事件不会把文档改回 ACTIVE；
- **消费线程不做重活**：解析/切分在专用 `ingestExecutor` 上执行，消费线程只做校验与入队；队列满抛 `RejectedExecutionException` → 消息不确认 → Broker 自动重投。

| 结局 | 触发 | 结果 |
|---|---|---|
| 正常确认 | 处理成功 | ack，消息出队 |
| 过期丢弃 | 版本护栏拦截 / 幂等命中 | ack（**不是错误**），日志可查 |
| 死信 | 重投超过 3 次仍失败 | 进入重试队列，需人工介入（见 §8 DLQ 缺口） |
| 队列满重投 | 流水线背压 | 不确认，稍后重投（自愈，无需人工） |

**索引消费组**（`DocumentIndexConsumer`）在 UPSERT 时**先写 ES、再写向量库**——任一失败即抛异常不确认消息，保证两个索引最终一致而不是各写一半。DELETE 事件先查权威源：分片已重新生效（文档被恢复）则跳过删除，防止过期删除事件把已恢复内容从索引抹掉。

#### 4.1.5 分片标识与幂等（内容寻址）

```
chunk_id = UUIDv5(namespace, doc_id + ":" + content_hash + ":" + occurrence_no)
```

- **内容寻址**：同一文档重复解析产出相同 chunk_id，重试天然幂等，不产生重复分片；
- **occurrence_no 必须带**：同一文档内两段完全相同的文本（页眉、空行块）若只按 `doc_id + content_hash` 派生会碰撞，其中一个分片被覆盖丢失；出现序号按**内容哈希分组**统计，既区分重复内容又不因无关分片增删而漂移；
- UUIDv5（SHA-1 变体）自行实现——JDK 的 `nameUUIDFromBytes` 是 v3（MD5），口径不一致。

#### 4.1.6 解析与切分

| 环节 | 实现 | 说明 |
|---|---|---|
| 文件解析 | Tika（PDF/Office/文本），`LimitingContentHandler` 控量 | 上限：200 页 / 5 万单元格 / 20MB 正文字节，超限**即失败**（PARSE_FAILED），不静默截断 |
| 网页抓取 | jsoup + `SsrfGuard`（私网地址拦截）+ `UploadGuard` | 抓取独立舱壁（webCrawl=4）防洪峰打满容器线程池 |
| 清洗 | `ContentCleaner` | 去脚本/样式/噪音空白；正文哈希 `ContentHasher` 供内容级去重 |
| 切分路由 | `ChunkerRegistry` 按 `docType` 路由 | 专用策略：Markdown 结构分块（按标题层级）；兜底：递归字符分块（1000 字符 / 100 重叠 / 最小 50）；**未匹配类型兜底兜住，绝不中断** |

**解析失败语义**（终态 `PARSE_FAILED`，不重试不自动恢复）：

| 状态 | 含义 | 对检索的影响 |
|---|---|---|
| `PENDING` | 已受理未加工 | 不可检索（秒级窗口，正常） |
| `ACTIVE` | 已生效 | 可检索（索引事件已投递） |
| `PARSE_FAILED` | 解析/切分失败（超限、损坏、OCR 缺失） | 不可检索；管理面可见失败原因，修复后需重新上传或重建索引 |
| `DELETED` | 软删 | 不可检索；索引侧由删除事件清理 |

#### 4.1.7 状态查询

`GET /api/v1/documents/status/{docId}`：返回文档状态（含失败原因与版本），供上传方轮询「受理 → 生效」进度。


### 4.2 检索链路：双路召回 → RRF → 回表

#### 4.2.1 总览

```mermaid
flowchart TD
    A["POST /api/v1/retrieve<br/>{query, topK, bizDomain?}"] --> B["GatewayAuthFilter 三道闸门<br/>X-MCP-Token（常量时间比对，未配置即全拒）<br/>X-User-Id 缺失 → 401；X-User-Scopes 输入解析"]
    B --> C["GatewayIdentityResolver 身份解析<br/>授权组 → 可见范围（租户/业务域/权限标签/授权组）<br/>scope 只能收窄；请求 bizDomain 收窄（不可见 → 400）"]
    C --> D["入口整形<br/>query 截断 512 字符；topK 缺省 10、上限 50"]
    D --> E["VisibilityFilterFactory<br/>生成同一份权限过滤（两路共用，同构）"]
    E --> F{"800ms 时间预算内"}
    F -- "预算耗尽" --> Z["跳过后续通路<br/>返回已召回的部分结果 + degraded"]
    F -- "预算充足" --> G["向量通路（通道容灾链）<br/>按顺序：dashscope → ollama<br/>每通道：Embedding → 查该通道自己的 collection"]
    F -- "预算充足" --> K["关键词通路<br/>ES BM25（ik_max_word / ik_smart）"]
    G --> R["RRF 融合<br/>score = Σ 1/(60 + rank)"]
    K --> R
    R --> M["RetrievalService 回表（MySQL）<br/>批量 chunk_id IN：状态/版本/租户/业务域/标签 OR/授权组 AND"]
    M --> N["正文截断（总量 2 万字符）+ 组装"]
    N --> O["响应 chunks + mode + degraded + vectorSource"]
    O -. "异步" .-> P[("audit_query_log 检索审计<br/>写失败不影响结果")]
```

#### 4.2.2 双路召回与 RRF 融合

- **向量通路**：按通道顺序尝试，**首个可用通道胜出**（不做跨通道融合——不同向量空间的相似度分数不可比，融合跨空间排名没有意义）；单字 query（按 Unicode codePoint 计）**禁用关键词路**（中文分词器对单字匹配不稳定，会返回空集，表现为「搜不到」）；
- **关键词通路**：ES BM25，IK 分词（无 IK 插件自动降级 smartcn / standard）；
- **RRF 融合**：`score(d) = Σ 1/(60 + rank_i(d))`，rank 从 1 计；命中两路的分片天然加分；
- **两路并行**、互不阻塞：一路失败/降级不影响另一路；
- 「通路失败」与「通路正常但无命中」是两回事——**后者不算降级**。

#### 4.2.3 回表校验（不可跳过）

召回结果只携带 `chunkId + 分数`，正文与可见性一律回 MySQL 权威源批量校验（`chunk_id IN (...)`，占位符按批次展开）后组装：

| 校验项 | 规则 | 不通过的处理 |
|---|---|---|
| 分片状态 | 必须 `ACTIVE` | 剔除（计数进审计 candidatesKilled） |
| 版本一致 | `doc_chunk.version == doc_info 当前版本` | 剔除（旧版本分片已失效） |
| 租户 / 业务域 | 与本次可见范围一致 | 剔除（索引脏数据兜底） |
| 权限标签 | 命中任一 OR | 剔除 |
| 授权组 | 组间 OR、组内 AND | 剔除 |
| 正文长度 | 单次总量上限 2 万字符（防大 chunk 撑爆上游上下文） | 截断并标注 |

> 回表是权限的**第二道闸门**：即使 Qdrant/ES 里被写入了脏数据（或索引滞后于删除），也不会泄漏给无权用户。


#### 4.2.4 降级与容灾：通路 × 通道两级

```mermaid
flowchart TD
    V["向量通路"] --> CH{"通道容灾链"}
    CH -- "dashscope 可用" --> V1["embedding + 查 hola_rag_chunk<br/>vectorSource=dashscope"]
    CH -- "dashscope 不可用<br/>（超时/熔断/无 key）" --> V2["切换 ollama<br/>embedding + 查 hola_rag_chunk_ollama<br/>vectorSource=ollama + degraded=true"]
    CH -- "所有通道全挂" --> VF["向量通路失败"]
    K["关键词通路"] --> KF{"ES 可用？"}
    KF -- "是" --> K1["BM25 正常"]
    KF -- "否" --> KF2["关键词通路失败"]
    VF --> MODE{"实际生效模式"}
    KF2 --> MODE
    V1 & V2 & K1 --> MODE
    MODE -->|"两路可用"| BOTH["mode=BOTH degraded=false"]
    MODE -->|"仅向量"| VO["mode=VECTOR_ONLY degraded=true"]
    MODE -->|"仅关键词"| KO["mode=KEYWORD_ONLY degraded=true"]
    MODE -->|"两路皆挂"| NONE["mode=NONE<br/>返回空结果，不编造"]
    V2 -->|"切到备用通道也算降级"| DEG["degraded=true<br/>运维必须看得见"]
```

**降级判定规则**：

- `mode`：BOTH / VECTOR_ONLY / KEYWORD_ONLY / NONE；
- `degraded = (mode != BOTH) || (vectorSource 不是主通道)`——**切到备用通道也算降级**（主通道已不可用，必须让运维看得见）；
- 两路均不可用 → `mode=NONE`，返回**空结果**并打 ERROR 日志，**绝不编造内容**；
- 时间预算（800ms）耗尽 → 跳过尚未发起的通路，返回已召回的**部分结果** + degraded；
- 响应携带 `vectorSource`（`dashscope` / `ollama`）：调用方可感知当前向量来源。

**向量通道铁律**（配置注释原文，违反即召回质量静默劣化）：

1. 不同模型的向量空间**不可比，即使维度相同也不能混用一个 collection**；每个通道必须有自己的 collection；
2. 启用备用通道必须走完**三步**：配置 → 启动（自动建集合）→ 回填（`chunk_vector_state` 覆盖率达标）——**空备份索引上的故障转移只会返回 0 条，比不做容灾更糟**；
3. Ollama 必须走 OpenAI 兼容端点 `/v1/embeddings`（原生 `/api/embeddings` 返回空向量）。

#### 4.2.5 检索审计（`audit_query_log`）

每次检索异步落一条审计（写失败**不影响检索结果**）：查询词、topK、身份（租户/业务域/授权组）、**通路模式与降级标记、向量来源通道**、候选数 / 存活数 / 剔除原因计数（`candidatesKilled` 等）、各阶段耗时、结果规模。用途：质量复盘（「为什么搜不到」）、降级监控（degraded 比例）、慢查询定位。

### 4.3 知识库管理面（Chatte 后台用）

四写操作 + 三读操作，全部经网关 R26 直达（`/rag/api/v1/admin/*` → 引擎 `/api/v1/admin/*`），写操作要求 `kb:{域}:write` scope，**管理写操作全量留痕**（谁、何时、对哪个文档、做了什么）。

```mermaid
stateDiagram-v2
    [*] --> PENDING: 受理
    PENDING --> ACTIVE: 加工成功
    PENDING --> PARSE_FAILED: 解析失败（终态）
    ACTIVE --> ACTIVE: 编辑（version+1 → 旧分片失效 → 新分片索引）
    ACTIVE --> DELETED: 软删（version+1 → 删除事件）
    DELETED --> ACTIVE: 恢复（version+1 → 重建索引）
    ACTIVE --> ACTIVE: 重建索引（重新走切分与索引，不清 authority）
    DELETED --> [*]
```

| 操作 | 端点 | 语义 |
|---|---|---|
| 分页列表 | `GET /api/v1/admin/documents/page` | 按 `bizDomain` / `status` / `keyword` / 分页过滤 |
| 详情 | `GET /api/v1/admin/documents/{docId}` | 含状态、版本、失败原因、分片统计 |
| 编辑 | `PUT /api/v1/admin/documents/{docId}`（202） | version+1 → 事务消息 UPSERT；**生效分片先失效再索引**（避免新旧版本同时可召回） |
| 软删 | `DELETE /api/v1/admin/documents/{docId}`（202） | version+1 → 事务消息 DELETE；权威源先行置 DELETED，索引异步清理 |
| 恢复 | `POST /api/v1/admin/documents/{docId}/restore`（202） | version+1 → 重新投递索引；**过期的删除事件不会把已恢复分片从索引抹掉**（索引消费组先查权威源） |
| 重建索引 | `POST /api/v1/admin/documents/{docId}/reindex`（202） | 按当前正文重新切分与索引，用于解析规则升级后补救 |
| 可见范围上下文 | `GET /api/v1/admin/acl-context` | 当前身份可见的业务域与授权组——**前端下拉数据以引擎为准**，避免前端硬编码漂移 |

所有写操作返回 **202**（受理语义）：版本 +1 与事件投递同步完成，索引生效是异步的（秒级窗口）。


### 4.4 一致性兜底任务（2 个定时 + 2 个按需触发，多实例 ShedLock 互斥）

| 任务 | 周期 / 阈值 | 职责 |
|---|---|---|
| `PendingCompensationTask`（委托 `PendingCompensationScanner`） | **定时**：每 5 分钟（`rag.ingest.pending-scan-interval-ms`）；滞留阈值 10 分钟 | 扫 `PENDING` 文档：事务消息丢失 / 消费一直失败导致的滞留 → **兜底重投**事件（普通消息）；批量 100 |
| `VectorChannelBackfillTask` | **定时**：每 10 分钟（`embedding.backfill-interval-ms`） | 按 `chunk_vector_state` 找**备用通道缺口**（权威源生效但该通道无写入状态）→ 补写向量——保证容灾切换时备用索引不空 |
| `IndexReconcileTask` | **未接定时**（当前无调用方，仅测试构造） | 权威源 vs **ES** 差异对账：缺失**自动补写**、多余**自动删除**，超阈值（100 条 / 0.1%）打 ERROR 告警；结果只返回内存对象，`reconcile_report` 表已建但**无写入方** |
| `KeywordIndexSelfHeal` | **按需触发**：启动 / 索引事件失败时 | ES 索引 mapping 自愈（自动建索引 / 修 mapping）——修「上传成功但检索不到」类问题 |

```mermaid
flowchart LR
    subgraph AUTH["权威源 MySQL"]
        DOC[("doc_info / doc_chunk")]
        VST[("chunk_vector_state<br/>分片 × 通道写入状态")]
    end
    SCAN["PendingCompensationScanner<br/>PENDING 滞留 >10min"] -->|"重投事件"| MQ[("RocketMQ")]
    BF["VectorChannelBackfillTask<br/>备用通道缺口"] -->|"补写向量"| Q[("Qdrant 备用 collection")]
    DOC -.-> RC["IndexReconcileTask 对账修复<br/>（未接定时，能力就绪）"]
```

### 4.5 数据模型（MySQL，Flyway 迁移统一管理）

| 表 | 作用 | 关键字段 |
|---|---|---|
| `doc_info` | 文档元数据（权威源） | `doc_id`、`tenant_id`、`biz_domain`、`title`、`owner_dept`、`status`（PENDING/ACTIVE/PARSE_FAILED/DELETED）、`version`、`doc_version_no`、`content_hash`、`object_key`（MinIO）、`vector_indexed` |
| `doc_chunk` | 分片（权威源，存全量正文） | `chunk_id`（内容寻址 UUIDv5）、`doc_id`、`version`、`content`、`heading_path`、`chunk_index`、`status`（ACTIVE/DELETED）、权限四元组 |
| `acl_user_group` | 用户 → 授权组映射 | `user_id`、`group_id`、`tenant_id`（租户取自这里，不采信调用方） |
| `acl_group` / 组域 / 组标签 | 授权组定义 | 组携带 `biz_domain` 集合与 `permission_tag` 集合 |
| `tx_log` | 事务消息本地事务表 | 与 `doc_info` 插入同事务写入，保证「受理记录 ⇄ 消息」一致 |
| `idempotent_store` | 消费幂等 | 消息指纹 → 是否已处理 |
| `chunk_vector_state` | 分片 × 向量通道写入状态 | 备用通道回填的缺口依据 |
| `audit_query_log` | 检索审计 | 见 §4.2.5 |
| 管理操作留痕表 | 管理写操作审计 | 谁 / 何时 / 哪个文档 / 做了什么 |
| `reconcile_report` | 对账报告 | 已建表，当前无写入方（`IndexReconcileTask` 未接调度，见 §4.4 / §8） |
| `index_version` | 索引版本管理 | 已建表，版本管理流程未全量启用（见 §8） |
| `shedlock` | ShedLock 分布式锁 | 定时任务多实例互斥 |

> schema 迁移策略：Flyway `baseline-on-migrate=false`——空库执行全部迁移；非空库无历史记录会**直接失败**（暴露问题而非掩盖）。**禁止手改线上表结构**，一律加 V 脚本。


---

## 5. 对接方式

### 5.1 调用拓扑（谁怎么调）

```mermaid
flowchart LR
    subgraph CALLERS["调用方"]
        MCP["mcp-servers<br/>（检索工具）"]
        GW["DubheHub 网关<br/>（管理面 / 写入）"]
    end
    subgraph ENGINE["HolaRAG :6300"]
        F["GatewayAuthFilter<br/>（所有 /api/** 必经）"]
    end
    MCP -- "POST /api/v1/retrieve<br/>X-MCP-Token + X-User-Id + X-User-Scopes + X-App-Id?" --> F
    GW -- "R26: /rag/api/* → /api/*<br/>X-MCP-Token + X-User-Id + X-User-Scopes" --> F
    F --> API["Controller 层"]
```

**对接前提**（缺一不可）：

1. 调用方与本服务部署在**同一可信网络**，请求必须先经过网关或 mcp-servers（**前端不得直连**）；
2. 共享凭证：`MCP_GATEWAY_TOKEN` 在引擎侧与上游侧配**同一个值**（引擎侧未配置 → 401 全拒，这是 **fail-safe 预期**）；
3. 上游负责认证并把**最终用户身份**注入请求头。

### 5.2 身份与鉴权契约

**三道闸门**（`GatewayAuthFilter`，作用于 `/api/**`，探针路径白名单放行）：

| 闸门 | 头 | 规则 | 失败 |
|---|---|---|---|
| ① 网关共享凭证 | `X-MCP-Token` | 与引擎配置**常量时间比对**（防时序侧信道） | 401（未配置 token 时同样 401） |
| ② 最终用户身份 | `X-User-Id` | 必须存在且非空 | 401 |
| ③ 功能 scope | `X-User-Scopes` | 逗号分隔；**仅作为可见范围的输入之一**，可缺失 | 缺失 → 不收窄（以授权组为准） |

**权限解析规则**（引擎侧，数据推导优先）：

| 输入 | 规则 |
|---|---|
| 租户 | 取自授权映射 `acl_user_group.tenant_id`；调用方显式指定必须落在映射内，跨租户用户须显式限定 |
| 业务域 | 授权组携带域集合 ∩ scope（`kb:{域}:read`，`kb:*:read` 通配 = 不收窄）；请求体 `bizDomain` 再与可见域求交，**不可见 → 400**（只能收窄） |
| 权限标签 / 授权组 | 全部来自授权组推导；调用方**无法通过请求参数扩大** |
| scope 写权限 | 管理面写操作要求 `kb:{域}:write`（网关侧校验）；引擎只消费身份头，**不解析 JWT**（JWT Resource Server 能力保留但生产主链路走网关注入头） |

> **为什么引擎不解析 JWT**：验签、续期、注销是网关与 user-center 的职责；引擎只信「可信上游注入的身份」。这让引擎无状态、无密钥耦合，但代价是**必须保证网络边界**（§7.4 安全红线）。

### 5.3 API 清单

#### 检索（mcp-servers / 网关转发）

`POST /api/v1/retrieve`

| 请求字段 | 类型 | 说明 |
|---|---|---|
| `query` | string | 查询词；超 512 字符截断并记录 |
| `topK` | int? | 缺省 10，上限 50（防大 topK 拖垮召回） |
| `bizDomain` | string? | **收窄条件**：与可见域求交，只能收窄；不在可见范围 → 400 |

| 响应字段 | 说明 |
|---|---|
| `chunks[].chunkId / docId / content / headingPath / score` | 融合排名后的分片（正文回表自权威源） |
| `mode` | `BOTH` / `VECTOR_ONLY` / `KEYWORD_ONLY` / `NONE` |
| `degraded` | 是否降级（单路 / 切备用通道 / 预算耗尽） |
| `vectorSource` | 向量来源通道（`dashscope` / `ollama`） |

#### 写入（网关 R26 转发）

| 端点 | 请求 | 响应 |
|---|---|---|
| `POST /api/v1/documents` | multipart：`file` + `bizDomain` + `title?` + `ownerDept?` + `permissionTags?` + `aclGroups?` | 202 `{docId, status=PENDING, version}`；403 域不可见 / 授权组不归属；429 配额超限 |
| `POST /api/v1/documents/crawl` | JSON：`url` + `bizDomain` + `title?`（空则用网页标题/URL）+ `ownerDept?` + `permissionTags?` + `aclGroups?` | 同上；SSRF 护栏拦私网地址；webCrawl 舱壁满 → 快速失败 |
| `POST /api/v1/documents/text` | JSON：`title`（必填）+ `content`（必填非空白）+ `bizDomain` + 其余可选 | 同上 |
| `GET /api/v1/documents/status/{docId}` | — | 文档状态 / 失败原因 / 版本（受理进度轮询） |

#### 管理面（网关 R26 转发，写操作需 `kb:{域}:write`）

见 §4.3 操作表：`GET /api/v1/admin/acl-context`、`GET /api/v1/admin/documents/page`、`GET /api/v1/admin/documents/{docId}`、`PUT /{docId}`（202）、`DELETE /{docId}`（202）、`POST /{docId}/restore`（202）、`POST /{docId}/reindex`（202）。

#### 探针（白名单，免鉴权）

`GET /actuator/health`（liveness / readiness 探针启用，`show-details: never`）。

### 5.4 错误码语义

| 码 | 场景 | 说明 |
|---|---|---|
| 200 | 检索成功 | 空结果也是 200（`mode=NONE` 或无命中，**不是错误**） |
| 202 | 写入 / 管理写受理 | 异步语义：version 已 +1，索引秒级生效 |
| 400 | 参数非法 / bizDomain 不在可见范围 / 跨租户歧义 | 拒绝发生在任何副作用之前 |
| 401 | `X-MCP-Token` 缺失或错误 / `X-User-Id` 缺失 | 引擎侧 fail-safe（token 未配置时同样 401） |
| 403 | 无权（域不可见 / 授权组不归属 / 管理写无 scope） | —— |
| 404 | 文档不存在 / 无权查看该文档 | 不区分「不存在」与「无权」（避免存在性探测） |
| 409 | 版本冲突（并发编辑） | —— |
| 429 | 租户写入配额超限 / 抓取舱壁满 | 与网关限流分工：网关限**请求次数**，这里限**租户写入成本** |


### 5.5 调用示例

```bash
# ① 检索（模拟 mcp-servers 透传身份头；本地直连调试用）
curl -s http://127.0.0.1:6300/api/v1/retrieve \
  -H 'Content-Type: application/json' \
  -H 'X-MCP-Token: <MCP_GATEWAY_TOKEN>' \
  -H 'X-User-Id: user-001' \
  -H 'X-User-Scopes: kb:cardiology:read' \
  -d '{"query": "支架术后抗凝方案", "topK": 10}'

# ② 文件上传（经网关 R26：/rag/api/* → /api/*）
curl -s -X POST http://<gateway>:6080/rag/api/v1/documents \
  -H 'X-MCP-Token: <MCP_GATEWAY_TOKEN>' \
  -H 'X-User-Id: user-001' \
  -F 'file=@指南.pdf' \
  -F 'bizDomain=cardiology' \
  -F 'permissionTags=internal' \
  -F 'aclGroups=cardio-editor'

# ③ 受理进度轮询
curl -s http://127.0.0.1:6300/api/v1/documents/status/<docId> \
  -H 'X-MCP-Token: <MCP_GATEWAY_TOKEN>' -H 'X-User-Id: user-001'

# ④ 管理面：分页列表（写操作另需 kb:{域}:write scope）
curl -s 'http://127.0.0.1:6300/api/v1/admin/documents/page?bizDomain=cardiology&status=ACTIVE&page=0&size=20' \
  -H 'X-MCP-Token: <MCP_GATEWAY_TOKEN>' \
  -H 'X-User-Id: admin-001' \
  -H 'X-User-Scopes: kb:cardiology:read,kb:cardiology:write'

# ⑤ 管理面：当前身份可见范围（前端下拉数据源）
curl -s http://127.0.0.1:6300/api/v1/admin/acl-context \
  -H 'X-MCP-Token: <MCP_GATEWAY_TOKEN>' -H 'X-User-Id: admin-001'
```

---

## 6. 启动方式

### 6.1 依赖清单（全部就绪才可启动）

| 依赖 | 端点 | 必要性 | 要点 |
|---|---|---|---|
| MySQL 8.0 | `127.0.0.1:3306`，库 `hola_rag`，账号 `hola/hola` | **必需** | Flyway 自动建表；**无需手工建库表**（建库即可） |
| RocketMQ 5 | Proxy `127.0.0.1:8876` | **必需** | 两个主题必须预建（见 6.3），`hola_rag_doc_change` 必须是 **TRANSACTION 类型** |
| Qdrant | `127.0.0.1:6333` | **必需** | 集合启动期自动创建/核对（探测超时 3s，与检索路径 100ms 分开） |
| Elasticsearch | `127.0.0.1:9200` | **必需** | 装 **IK 插件**（版本必须与 ES 一致）；无 IK 自动降级 smartcn/standard（中文召回质量下降） |
| MinIO | `127.0.0.1:9000`，bucket `hola-rag` | **必需**（生产） | `OBJECT_STORE_TYPE=local` 可退化为本地盘（仅单实例） |
| Nacos | `127.0.0.1:8848` | 可选 | `optional:` 前缀：不可用时跳过，不阻塞启动；多实例部署建议启用 |
| DashScope API Key | 环境变量 | 可选 | 未配置 → 主通道直接失败并切备用通道（不发无鉴权请求） |
| Ollama | `127.0.0.1:11434`（`/v1/embeddings`） | 可选 | 备用通道；模型 `qwen3-embedding:0.6b`，1024 维 |

### 6.2 关键环境变量（完整清单见 `rag-web/src/main/resources/application.yml`）

| 变量 | 默认 | 说明 |
|---|---|---|
| `MYSQL_URL` / `MYSQL_USERNAME` / `MYSQL_PASSWORD` | `127.0.0.1:3306/hola_rag` / `hola` / `hola` | 权威源 |
| `ROCKETMQ_PROXY_ENDPOINT` | `127.0.0.1:8876` | gRPC Proxy |
| `ELASTICSEARCH_URIS` | `http://127.0.0.1:9200` | BM25 |
| `QDRANT_REST_URL` / `QDRANT_COLLECTION` | `127.0.0.1:6333` / `hola_rag_chunk` | 向量主通道集合 |
| `DASHSCOPE_API_KEY` | 空 | 主通道（空 = 通道失败切备用） |
| `OLLAMA_BASE_URL` / `QDRANT_COLLECTION_FALLBACK` | `http://127.0.0.1:11434/v1` / `hola_rag_chunk_ollama` | 备用通道 |
| `MCP_GATEWAY_TOKEN` | 空 | 网关共享凭证；**空 = 所有 /api/** 401**（fail-safe） |
| `OBJECT_STORE_TYPE` / `MINIO_*` | `minio` | 对象存储 |
| `NACOS_SERVER_ADDR` | `127.0.0.1:8848` | 注册/配置 |
| `RETRIEVAL_BUDGET_MILLIS` / `RETRIEVAL_MAX_TOP_K` | 800 / 50 | 检索预算与上限 |
| `UPLOAD_QUOTA_PER_MINUTE` | 10 | 租户写入配额 |


### 6.3 本地启动步骤

#### ① 起中间件（Docker 为例）

```bash
# MySQL：建库即可（Flyway 自动建表）
docker run -d --name mysql -p 3306:3306 \
  -e MYSQL_ROOT_PASSWORD=root -e MYSQL_DATABASE=hola_rag \
  -e MYSQL_USER=hola -e MYSQL_PASSWORD=hola mysql:8.0

# Qdrant
docker run -d --name qdrant -p 6333:6333 qdrant/qdrant

# ES（含 IK 插件，版本必须一致；无 IK 会自降级，中文召回变差）
docker run -d --name es -p 9200:9200 \
  -e discovery.type=single-node -e xpack.security.enabled=false \
  <es-with-ik-image>

# MinIO
docker run -d --name minio -p 9000:9000 -p 9001:9001 \
  -e MINIO_ROOT_USER=minioadmin -e MINIO_ROOT_PASSWORD=minioadmin \
  minio/minio server /data --console-address ':9001'
```

#### ② RocketMQ：起 broker → **改 brokerIP1 重启** → 起 proxy（独立进程）→ 建主题

```bash
# 本机必须把 brokerIP1 改成 127.0.0.1，否则 proxy 转发到容器内网地址，客户端报错
# RocketMQ 5：proxy 是独立进程，注册需要 broker 先就绪
mqadmin updateTopic -n 127.0.0.1:9876 -t hola_rag_doc_change -c DefaultCluster -a +message.type=TRANSACTION
mqadmin updateTopic -n 127.0.0.1:9876 -t hola_rag_chunk_index -c DefaultCluster -a +message.type=NORMAL
```

> `hola_rag_doc_change` **必须是 TRANSACTION 类型**（普通主题发不出事务消息）；两个主题分开是因为消息形状不同，共用会互相偷取。

#### ③ 构建与启动

```bash
./mvnw -B clean package -DskipTests
export MCP_GATEWAY_TOKEN=dev-token
export DASHSCOPE_API_KEY=sk-xxx          # 可选：不配则直接走 ollama 备用通道
java -jar rag-web/target/rag-web-*.jar
```

> 本机没起 Nacos 也没关系（`optional:` 导入失败不阻塞）；但本地 Nacos 的 **gRPC 9848/9849 端口**若不放开，客户端会反复重连告警——纯本地开发可临时关闭注册。

#### ④ 验证（启动即自查 + 冒烟）

```bash
curl -s http://127.0.0.1:6300/actuator/health        # UP（liveness/readiness 探针启用）
# 需带 §5.5 的三个头（Token / UserId / Scopes）
curl -s http://127.0.0.1:6300/api/v1/retrieve \
  -H 'X-MCP-Token: dev-token' -H 'X-User-Id: u1' -H 'Content-Type: application/json' \
  -d '{"query": "smoke", "topK": 1}'                  # 200 + chunks/mode/degraded
```

启动期自查项（日志可见）：Flyway 迁移执行 → Qdrant 集合核对/创建 → ES 索引与 IK 可用性探测 → ShedLock 表就绪 → MQ 消费者订阅。

### 6.4 多实例部署约束

- 对象存储**必须** `minio` 模式（`local` 模式各存一份，跨实例不可见）；
- 定时任务靠 ShedLock 互斥（锁超时 30 分钟 > 任务最长执行时间）；
- 消费幂等保证多实例重复消费安全；无状态可任意扩容；
- `MCP_GATEWAY_TOKEN` / 数据库 / MQ 端点等在所有实例**保持一致**（建议收敛到 Nacos 配置 `hola-rag.yml`）。

### 6.5 测试与验证

- **88 个单元测试**（rag-core 38 / rag-web 44 / rag-mq 6）：领域逻辑不依赖外部中间件，MQ / 存储 用接口注入或 Testcontainers；
- surefire 统一 `-Dfile.encoding=UTF-8`，断言消息含中文不出乱码；
- 端到端验证路径（本机）：上传 → `status` 轮询到 ACTIVE → 检索命中 → 管理面软删 → 检索不再命中（见 §5.5 示例）。


---

## 7. 注意点

### 7.1 部署硬性检查项（缺一项就「起不来 / 调不通」）

| # | 检查项 | 症状（漏配时的表现） |
|---|---|---|
| 1 | RocketMQ `hola_rag_doc_change` 主题为 **TRANSACTION 类型** | 事务消息发送失败，上传 500 |
| 2 | 本机 broker 的 `brokerIP1` 改为 `127.0.0.1` | proxy 转发到容器内网地址，客户端连不上 |
| 3 | proxy **独立进程**且在 broker 注册完成后再起 | 消费者订阅失败 |
| 4 | ES 装了**版本一致的 IK 插件** | 自动降级 smartcn/standard，中文召回质量「莫名变差」 |
| 5 | `MCP_GATEWAY_TOKEN` 引擎侧与上游侧一致 | 401 全拒（引擎侧未配置时**同样 401**，fail-safe 是预期不是 bug） |
| 6 | MinIO bucket 可写（多实例必须 minio 模式） | 上传失败 / 跨实例文件不可见 |
| 7 | Ollama 用 **`/v1/embeddings`**（OpenAI 兼容端点） | 原生 `/api/embeddings` 返回**空向量**，检索静默劣化 |
| 8 | Qdrant 探测超时（3s）与检索超时（100ms）分开 | 本地 Docker 冷启动被误判「Qdrant 不可用」，应用起不来 |

### 7.2 已知工程坑速查（踩过的坑，改代码前先看这里）

| 坑 | 现象 | 原因与规避 |
|---|---|---|
| JdbcTemplate `IN` 占位符 | SQL 异常 | 占位符必须按集合大小动态展开，不能写死一个 `?` |
| MinIO 多实例 | 文件「时有时无」 | local 存储模式不支持多实例；必须切 minio 共享桶 |
| 备用通道「空索引」 | 切换后返回 0 条，用户以为「没查到」 | 启用通道必须走完**配置 → 启动 → 回填**三步；回填按 `chunk_vector_state` 缺口自动补 |
| 混用 collection | 召回「莫名变差」，无报错 | 不同模型向量空间不可比；一通道一集合（维度各自声明） |
| Ollama 原生端点 | 空向量 | 见 7.1 #7 |
| bulkhead aspect order | **应用起不来**（属性绑定失败） | bulkhead 没有切面，**不要**写 `bulkhead-aspect-order` |
| Flyway baseline | 老环境表结构漂移 | `baseline-on-migrate=false` 有意为之：非空库无历史记录直接失败，暴露问题 |
| 老版本事件乱序 | 新内容被旧内容覆盖 / 已删文档复活 | 版本护栏丢弃过期事件；消费端「不复活已删文档」；恢复后过期删除事件被跳过 |
| 单字中文 query | 「搜不到」 | 引擎已自动禁用关键词路（纯向量）；这是代码内建行为，不是配置 |
| 注入身份头伪造 | 越权 | 网关会**覆盖**外部同名头；引擎只信可信上游——绝不能把引擎端口直接暴露给公网 |
| 202 ≠ 已可检索 | 上传成功立刻检索不到 | 受理与索引异步（秒级窗口），属**设计预期**；用 `status` 轮询或稍后重试 |
| 日志 MDC 写法 | Logback PARSER_ERROR | MDC 取值必须 `%X{instance_id:-unknown}`，不能写成对齐修饰符 |

### 7.3 检索对接铁律（给调用方的约束）

1. **必须**透传 `X-User-Id`（+ `X-User-Scopes`）；缺失 = 401。**不允许**用服务账号身份代查（审计与权限都会失真）；
2. **不允许**在调用方过滤权限——引擎已做行级过滤，客户端再过滤只会造成「双重口径」;
3. `topK` 不要传超大值（上限 50）；正文总量已限 2 万字符；
4. `mode=NONE` / 空结果**不是错误**：上游应正常处理「没有知识」而非报错重试；
5. `degraded=true` 建议透传给可观测层（主通道故障的可感知信号）；
6. 上游不要缓存检索结果超过权限变更周期（权限以引擎侧实时推导为准）。

### 7.4 安全红线

- **引擎端口（:6300）不得直接暴露**：鉴权靠「共享令牌 + 可信上游注入身份」，一旦网络边界失守，身份头可被伪造；
- `MCP_GATEWAY_TOKEN` 属共享密钥，走环境变量 / 配置中心注入，**严禁提交明文**（曾内嵌的百炼 key 已被封禁并从配置移除）；
- 租户、权限标签、授权组一律**服务端推导**，请求参数只能收窄；
- 检索审计与管理留痕**只增不改**，合规追溯的依据。


---

## 8. 不足与演进方向

### 8.1 当前不足（如实清单，对接前请知悉）

| # | 不足 | 影响 | 现状与临时规避 |
|---|---|---|---|
| 1 | **扫描件 PDF 无文本层 → `PARSE_FAILED`** | 这类文档完全不可检索 | 无 OCR；需先转文字版再上传，或走管理面 rebuild（OCR 在演进项） |
| 2 | **Cross-Encoder 精排默认关闭** | 召回排序靠 RRF，语义精度有上限 | 配置能力已预留；重排模型链路（拉取候选 → 打分 → 截断）待启用 |
| 3 | **`index_version` 表已建但版本管理未全量启用** | 换 embedding 模型的全量重建尚未流程化 | 目前换模型 = 新通道 + 新 collection + 回填；旧通道退役需人工 |
| 4 | **死信队列（DLQ）缺人工处置闭环** | 重投 3 次仍失败的消息停在重试队列 | 依赖日志告警 + 人工排查；`dlq_review` 流程在演进项 |
| 5 | **无标签文档对「有标签读者」不可见** | 标签侧写入缺口：分片无标签推导 | 与权限模型语义一致（宁漏勿泄），但会造成「配了标签就反而看不到」的困惑 |
| 6 | **对账任务未接调度** | `IndexReconcileTask`（权威源 vs ES，自动修复 + 超阈值告警）在运行链路中**没有任何调用方**，等于没生效；`reconcile_report` 表已建无写入 | 接线是纯装配工作（`@Scheduled` + `TaskLock` + 结果落表）；日常一致性目前靠「重投 + 回填」两个已生效任务 |
| 7 | **无外部观测体系对接（veritas）** | 指标只有日志与审计表 | 检索审计已含降级/耗时数据，可先从审计表聚合做看板 |
| 8 | embedding 容灾变更收尾中 | `add-embedding-failover`（Ollama 备用通道）规范文档同步中 | 代码已可用（通道链 + 回填 + vectorSource 标注） |

### 8.2 演进方向

| 方向 | 内容 | 优先级 |
|---|---|---|
| **解析能力** | OCR 兜底（扫描件 PDF → 文本层）、更多 docType 专用解析器 | 高 |
| **排序质量** | 启用 Cross-Encoder 精排（候选拉取 → 重打分 → 截断），RRF 之后可选加 | 高 |
| **模型治理** | `index_version` 全量启用：索引版本化、按版本灰度切换、旧通道自动退役 | 高 |
| **运维闭环** | 全量重建任务（rebuild_task）+ 管理面触发入口；DLQ 死信处置流程（dlq_review） | 中 |
| **可观测** | 接入平台 veritas：检索质量/降级率/延迟指标直报，替代日志聚合 | 中 |
| **写入面** | 标签侧写入补齐（无标签文档对有标签读者可见性策略重估） | 中 |
| **多语言** | 分词与分块的多语言策略（当前以中文为主） | 低 |
| **配额细化** | 租户配额从「每分钟次数」扩展到存储/分片数维度 | 低 |

---

## 附：文档地图

| 想深入 | 去处 |
|---|---|
| 平台全景 / 中间件矩阵 / 端到端流程 | `docs/万能医疗.md`（同步副本，真源在平台仓） |
| 规格与变更史 | `openspec/specs/`（18 份规格）与 `openspec/changes/`（已归档 13 个变更） |
| 配置全量 | `rag-web/src/main/resources/application.yml`（每项均有注释与「为什么」） |
| 表结构演进 | `rag-web/src/main/resources/db/migration/`（Flyway V 脚本） |
