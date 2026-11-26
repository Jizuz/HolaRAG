# RAG 引擎技术架构文档

> 版本：v1.1
> 技术基线：Java 17 + Spring Boot 3 + Spring AI Alibaba + MySQL 8.0 + Qdrant + RocketMQ + MinIO
> 核心原则：**MySQL 是权威源，Qdrant 是可替换的 ANN 向量索引缝，mcp-servers 是轻量包装层，RAG 应用独立部署。**

## 文档概述

### 1.1 目标

基于 **Spring AI Alibaba** 自研企业级 RAG 引擎，参考「权威源 + 向量索引分离」架构：MySQL 作为业务权威数据源，Qdrant 作为向量检索存储，MCP-Servers 作为上层工具调用薄包装层；实现文档解析、分块、向量化、混合检索、权限管控、增量同步、全量重建、MCP 工具对外服务的整套能力。

### 1.2 技术栈基线

| 组件 | 选型说明 |
|---|---|
| 核心框架 | Spring AI Alibaba（文档加载、Embedding、Prompt、模型对接） |
| 业务数据库 | MySQL 8.0（文档元数据、Chunk 元数据、权限、治理状态、内容哈希） |
| 向量数据库 | Qdrant，通过自定义 `VectorIndex` 接口封装，便于未来替换为 Milvus 等 |
| 消息队列 | RocketMQ，用于增量文档同步事件 |
| 对象存储 | MinIO（存储原始文档文件，MySQL 只维护对象 key 元数据） |
| API 通信 | Spring WebMvc / WebFlux，HTTP 接口；MCP 协议对外提供 retrieve 工具 |
| 检索增强 | Qdrant 稠密向量检索 + BM25 关键词检索 + RRF 融合 + Cross-Encoder 重排 |
| 工具层 | mcp-servers，仅 MCP 协议适配，不包含任何 RAG 业务逻辑 |

### 1.3 约束与设计目标

1. **数据权威在 MySQL**：向量库仅保存检索所需的最小集合：`chunk_id`、向量、过滤标签；完整 chunk 内容、权限、状态全部落 MySQL。
2. **向量库可插拔**：全部向量操作封装 `VectorIndex` 抽象接口，业务代码不直接依赖 Qdrant SDK。
3. **最终一致性模型**：增量 MQ 消费 + 定时对账校验 + 全量重建三层兜底；向量库删除允许异步延迟，查询依靠 MySQL 回表做最终正确性校验。
4. **权限前置 + 回表双重校验**：Qdrant payload 携带业务域、权限标签做前置过滤；检索结果必须回表 MySQL 再次校验状态与权限，防止向量库脏数据泄露。
5. **分层部署**：RAG 核心应用独立部署；mcp-servers 为薄代理，仅做 MCP 协议与 RAG HTTP 接口的转换。

---

## 一、系统整体组成

### 1. Spring Boot RAG 核心应用（独立部署）

> 整个 RAG 业务逻辑全部在此服务，对内提供 HTTP 检索接口，**不直接暴露 MCP 协议给客户端**。

职责：

1. 文档解析、多格式加载、网页抓取、内容清洗；
2. 文档分块：可插拔 Chunker 策略，按文档类型路由分块逻辑；
3. Spring AI Alibaba Embedding 调用，模型版本管理；
4. 向量索引抽象层实现（Qdrant 适配器）；
5. 双路召回、RRF 融合、Cross-Encoder 重排的检索编排；
6. MySQL 元数据 CRUD、权限校验、状态治理；
7. MQ 事件消费，增量索引更新；
8. 定时对账任务、全量重建任务；
9. 对外 HTTP 接口：`POST /retrieve` 检索接口、文档写入接口、管理接口。

### 2. mcp-servers 轻量包装层（独立服务）

> **无任何 RAG 业务逻辑，纯协议适配层。**

- 对外暴露 MCP 协议工具 `retrieve(query, top_k, biz_domain?)`；
- 内部是 HTTP 客户端（WebClient）调用 RAG 核心应用的 `POST /retrieve` 接口；
- 将 RAG 返回结果转换为 MCP 工具返回格式，保留来源引用信息（doc_id、uri、章节路径）；
- 处理超时、降级；RAG 核心服务故障时返回明确错误，禁止自行编造检索答案。

### 3. MySQL（权威数据源）

存储：

1. **文档主表 doc_info**：`doc_id`、原始文件对象 key、文档类型 `doc_type`、业务域 `biz_domain`、权限标签 `permission_tag`、状态 `status`（PENDING / ACTIVE / DELETED）、文档指纹 `content_hash`、版本 `version`；
2. **chunk 分片表 doc_chunk**：`chunk_id` 主键、`doc_id` 外键、chunk 内容文本、`doc_type`、`heading_path` 章节路径、`chunk_strategy` 分块策略、`biz_domain`、`permission_tag`、`content_hash` 分片指纹、`vector_indexed` 是否完成向量入库、`version` 版本号。

> 所有权限、删除状态、治理状态以 MySQL 为准；向量库仅用于加速召回。

### 4. Qdrant（VectorIndex 实现）

> 只存检索最小数据集：`chunk_id`、向量 vector、payload 过滤标签集合（`biz_domain`、`permission_tag`），**不存储完整 chunk 文本内容**。

- 利用 Qdrant payload filter 做前置业务域、权限过滤；
- 支持稠密向量检索，支持 Qdrant 原生混合检索（稠密 + 稀疏 BM25 + RRF）；
- 实现自定义 `VectorIndex` 接口：upsert、delete、query；
- collection 支持别名机制，用于全量重建时原子切换索引。

### 5. MQ 增量同步通道

- 文档新增 / 更新 / 删除写入 MySQL 后，发送 MQ 事件；事件携带 `doc_id`、`version`、`operation`（UPSERT / DELETE）；
- RAG 核心应用消费 MQ 事件驱动解析、分块、向量化、向量库更新；
- 事件携带版本号，消费者实现 last-write-wins 幂等处理。

### 6. 对象存储 MinIO（可选）

存储 PDF、Word 等原始文件；MySQL 只保存对象存储 key，不保存原始大文件。

### 7. 系统分层架构
```
flowchart TB
subgraph "客户端层 Client"
MC[MCP Client<br/>AI Agent / LLM应用]
end

    subgraph "薄代理层 mcp‑servers【独立部署】"
        MS[MCP‑Servers<br/>仅协议转发<br/>❌无RAG业务逻辑]
        note1["仅暴露retrieve工具<br/>WebClient调用RAG HTTP接口<br/>增加：鉴权、超时熔断、审计日志【生产补齐】"]
    end

    subgraph "RAG核心应用 Spring‑Boot(Spring AI Alibaba)【独立部署】"
        direction TB
        subgraph "接入层&控制器"
            API[HTTP接口层<br/>POST /retrieve<br/>文档写入/管理接口]
            filter["安全拦截器【生产补齐】<br/>OAuth2/JWT鉴权<br/>权限上下文解析<br/>接口限流、防攻击"]
        end

        subgraph "业务核心模块"
            PARSE[文档解析清洗模块<br/>PDF/OCR/Word/Markdown/Excel/网页抓取<br/>网页SSRF防护【生产补齐】]
            CHUNK[Chunker注册中心<br/>可插拔分块策略<br/>Markdown/条款/FAQ/表格/递归兜底]
            EMB[向量化模块<br/>Spring‑AI‑Alibaba EmbeddingClient<br/>向量合法性校验【生产补齐】]
            RETRIEVE[检索编排模块<br/>查询向量化｜双路召回｜RRF融合｜Cross‑Encoder Rerank<br/>MySQL回表校验]
            CONSUME[MQ事件消费模块<br/>增量文档消费｜幂等处理｜死信队列【生产补齐】]
            TASK[后台任务模块<br/>定时对账｜全量索引重建｜重建限速【生产补齐】]
        end

        subgraph "抽象适配层"
            VECTOR_IF[VectorIndex 抽象接口<br/>upsert / delete / query]
            Q_ADAPT[QdrantVectorIndex适配器<br/>实现VectorIndex接口]
        end

        subgraph "稳定性组件【生产补齐】"
            RES[Resilience4j熔断降级<br/>Embedding/Qdrant/MySQL/MQ外部依赖隔离]
            TP[线程池隔离<br/>retrieveExecutor(检索‑高优)<br/>ingestExecutor(入库‑低优)]
        end
    end

    subgraph "存储中间件层"
        MYSQL[(MySQL 8.0 权威源<br/>doc_info文档表｜doc_chunk分片表<br/>审计日志表audit_query_log【生产补齐】)]
        QDRANT[(Qdrant向量库<br/>仅存chunk_id+向量+过滤标签payload<br/>❌不存储chunk原文)]
        MQ[MQ消息队列 RocketMQ/RabbitMQ<br/>增量事件Topic + 死信Topic【生产补齐】]
        MINIO[(MinIO 对象存储<br/>原始文档文件)]
    end

    %% 连线-查询链路
    MC -->|MCP协议 tools/call retrieve| MS
    MS -->|HTTP调用 /retrieve| API
    API --> filter
    filter --> RETRIEVE
    RETRIEVE --> EMB
    RETRIEVE --> VECTOR_IF
    VECTOR_IF --> Q_ADAPT
    Q_ADAPT --> QDRANT
    RETRIEVE -->|批量回表校验状态&权限| MYSQL

    %% 连线‑写入链路
    IN[外部上传/文档导入] --> API
    API --> filter
    filter --> PARSE
    PARSE -->|内容哈希去重，写PENDING记录| MYSQL
    PARSE -->|原始文件存储| MINIO
    MYSQL -->|写入完成发送UPSERT/DELETE事件| MQ
    MQ --> CONSUME
    CONSUME --> CHUNK
    CHUNK -->|写入chunk元数据 vector_indexed=false| MYSQL
    CHUNK --> EMB
    EMB --> VECTOR_IF
    VECTOR_IF --> Q_ADAPT
    Q_ADAPT --> QDRANT
    CONSUME -->|更新vector_indexed=true| MYSQL

    %% 后台任务
    TASK -.->|读取有效chunk| MYSQL
    TASK -.->|全量重建/对账校验| QDRANT

    %% 稳定性依赖
    RES -.->|包装所有外部调用| EMB & Q_ADAPT & MYSQL & MQ
    TP -.->|隔离线程资源| RETRIEVE & CONSUME & TASK
```

---

## 二、核心功能详细设计

### 2.1 文档写入、解析与清洗

基于 Spring AI Alibaba DocumentLoader 做扩展，扩展多格式支持。

1. 支持输入源：本地文件上传、MinIO 文件引用、网页 URL 链接；
2. 解析能力：PDF（内置 OCR 兜底）、Word、Markdown、纯文本、Excel/CSV；网页 URL：网页抓取 → 正文提取，过滤导航栏、广告、页脚，输出 Markdown；
3. 内容清洗：空白字符标准化，去除页眉页脚，特殊非法字符过滤；
4. 指纹去重：文档级 `content_hash`；chunk 级 `content_hash`，避免重复入库；
5. 写入流程：文档解析完成后写入 MySQL 文档主表 `status=PENDING`；发送 MQ UPSERT 事件；等待消费者异步处理。

> 解析失败：标记数据库状态，记录异常日志，支持重试，接入告警。

### 2.2 可插拔分块 Chunker 框架

设计统一接口 `Chunker`，参考 Spring AI Alibaba DocumentSplitter 做二次封装。

```java
public interface Chunker {
    List<Chunk> split(DocumentRaw document, ChunkerContext context);
    String getSupportDocType();
}
```

- 策略注册层 `ChunkerRegistry`：根据 `doc_type` 路由选择对应分块器；低置信度文档类型进入待人工标注队列。

内置分块实现：

1. Markdown 结构感知分块：识别标题层级，每个 chunk 注入父级 `heading_path`；
2. 条款文档分块：按条款编号切分；
3. FAQ 分块：一问一答完整作为一个 chunk；
4. 代码文档：AST 解析，按函数、类切分；
5. 表格专项切分：保留行列结构，记录父文档指针；
6. 递归字符分块：通用叙事文本兜底策略。

每个 Chunk 输出携带元数据：`chunk_strategy`、`doc_type`、`heading_path`、`biz_domain`、`permission_tag`、`content_hash`，全部存入 MySQL chunk 表。

### 2.3 向量化与 VectorIndex 抽象层

#### 2.3.1 Embedding 模型管理

基于 Spring AI Alibaba EmbeddingClient；支持多模型版本配置；更换 Embedding 模型版本，触发全量重建向量索引。

#### 2.3.2 VectorIndex 抽象接口

```java
public interface VectorIndex {
    void upsert(String chunkId, float[] vector, Map<String, Object> filterTags);
    void delete(String chunkId);
    List<IndexRecord> query(float[] vector, int topK, Map<String, Object> filter);
}
```

- `QdrantVectorIndex` 实现该接口；业务代码不直接依赖 Qdrant SDK；后续切换 Milvus 仅新增实现类；
- `filterTags` 包含 `biz_domain`、`permission_tag`，同步存入 Qdrant payload 用于前置过滤。

### 2.4 检索链路设计

> 接口：`POST /retrieve`，RAG 核心应用内部接口，供 mcp-servers 调用。

1. 用户 query 入参，EmbeddingClient 生成查询向量；
2. **双路召回**：
   - 通路 1：`VectorIndex#query` Qdrant ANN 向量检索，传入 `biz_domain`、`permission` 前置过滤，返回候选 `chunk_id` 集合，取 `topK*2` 扩大候选池；
   - 通路 2：BM25 关键词召回（Qdrant 内置稀疏 BM25，或 MySQL FTS）；
3. **RRF 融合排序**：两路结果使用 Reciprocal Rank Fusion 融合分数；
4. 可选：Cross-Encoder 重排，对融合候选集做精排；
5. **MySQL 回表校验（不可跳过）**：批量 `WHERE chunk_id IN (...)` 查询 chunk 表，校验：
   - chunk 所属文档状态为 ACTIVE，非 DELETED；
   - 再次校验 `permission_tag` 权限；
   - 过滤软删除、未生效分片；
6. 组装返回结果：chunk 文本内容、doc_id、来源 URI、`heading_path`、分数，返回给 mcp-servers。

> 设计要点：Qdrant 前置过滤用于减少候选数量，MySQL 回表作为最终真相源。

### 2.5 数据同步与一致性

#### 2.5.1 新增 / 更新（增量）

```
文档上传/更新 → 解析清洗 → MySQL 文档表 status=PENDING
→ MQ 发送 UPSERT 事件{doc_id, version}
→ RAG 消费 MQ 事件
→ ChunkerRegistry 选择策略切分得到 Chunk 列表
→ 写入 MySQL chunk 表，vector_indexed=false
→ Embedding 生成向量
→ VectorIndex.upsert(chunkId, vector, filterTags)
→ 更新 MySQL chunk 记录 vector_indexed=true
```

幂等：事件携带 version；消费时对比 chunk 表 version，新才处理，旧版本直接丢弃。

#### 2.5.2 删除流程

```
删除请求 → MySQL 文档主表 status=DELETED（软删除）
→ MQ 发送 DELETE 事件{doc_id, version}
→ RAG 消费事件，获取该 doc_id 全部 chunkId，调用 VectorIndex.delete
```

> 向量库删除允许异步延迟；查询链路 MySQL 回表会过滤 DELETED 数据，向量库没删干净不影响业务正确性。

#### 2.5.3 全量重建索引

1. 手动 / 定时触发全量重建任务；
2. 创建全新 Qdrant collection；
3. 遍历 MySQL 所有状态 ACTIVE 的有效 chunk；批量向量化，批量 upsert 写入新 collection；
4. **重建窗口期增量双写**：MQ 增量事件同时写入旧 collection 与新 collection；
5. 重建完成，做数据比对补齐遗漏分片；
6. 使用 Qdrant 别名原子切换：业务流量切向新 collection；
7. 延迟一段时间后清理旧 collection。

#### 2.5.4 三层一致性兜底

1. MQ 增量事件：正常业务数据流；
2. **定时对账任务**：比对 MySQL 有效 `chunk_id` 集合与 Qdrant 中 `chunk_id` 集合；找出缺失、多余、状态不一致分片，自动修复；
3. **全量重建**：对账无法修复时的兜底手段。

### 2.6 MCP-Servers 工具层

工具定义 `retrieve(query: string, top_k?: int, biz_domain?: string)`：

1. MCP Client 发起 `tools/call` 调用 retrieve；
2. mcp-servers 内部 WebClient 调用 RAG 核心应用 `POST /retrieve`；
3. 将 RAG 返回的 chunk 列表转换为 MCP 协议工具结果，完整携带来源引用信息；
4. 设置 HTTP 超时；RAG 应用不可用返回错误，**禁止本地伪造检索结果**。

> 重要：mcp-servers 不能嵌入解析、分块、向量逻辑，仅代理转发。

### 2.7 可观测性与监控告警

1. 业务指标
   - MQ 消费延迟、MQ 消息积压告警；
   - 文档解析失败数、切分失败数，支持重试告警；
   - MCP 工具调用耗时统计、错误率；
   - 检索链路耗时：向量化、向量召回、BM25、rerank、回表各阶段埋点；
   - Qdrant 前置过滤后候选数量监控，告警过滤过狠导致召回不足。
2. 检索效果评估：维护 golden-set 测试数据集，定时跑批计算召回率、命中率，评估 RAG 效果；
3. Spring Boot Actuator 暴露健康检查；接入 Prometheus + Grafana。

### 2.8 数据库表关键字段约束

**文档主表 doc_info**

| 字段 | 说明 |
|---|---|
| doc_id | 主键 |
| object_key | MinIO 原始文件 key |
| doc_type | 文档类型 |
| biz_domain | 业务域标签 |
| permission_tag | 权限标签，多标签 JSON 存储 |
| status | PENDING / ACTIVE / DELETED |
| content_hash | 文档指纹 |
| version | 版本号 |

**Chunk 分片表 doc_chunk**

| 字段 | 说明 |
|---|---|
| chunk_id | 主键 |
| doc_id | 关联文档 id |
| chunk_text | 分片完整文本 |
| doc_type | 文档类型 |
| heading_path | 章节路径 |
| chunk_strategy | 分块策略名称 |
| biz_domain | 业务域 |
| permission_tag | 权限标签 |
| content_hash | 分片指纹 |
| vector_indexed | 布尔，是否写入向量库 |
| version | 分片版本号 |

> 即使第一版暂不实现全量重建，`vector_indexed`、`content_hash`、`version` 必须提前设计。

---

## 三、完整业务流程图

### 3.1 文档写入流程

```
文档/URL 输入
    ↓
解析加载（DocumentLoader 扩展）+ 清洗
    ↓
文档 content_hash 指纹去重
    ↓
写入 MySQL doc_info status=PENDING
    ↓
发送 MQ UPSERT 事件(doc_id, version)
    ↓ RAG 核心应用消费 MQ 事件
按 doc_type 获取对应 Chunker 策略执行切分
    ↓
写入 doc_chunk 表 vector_indexed=false
    ↓
EmbeddingClient 生成向量
    ↓
VectorIndex.upsert 写入 Qdrant
    ↓
更新 doc_chunk vector_indexed=true
```

### 3.2 查询检索流程

```
MCP Client
    ↓ MCP 协议 tools/call retrieve
mcp-servers（轻量代理层）
    ↓ HTTP POST /retrieve
RAG 核心应用
    ↓
query 文本向量化（EmbeddingClient）
    ↓
并行执行：
  ① VectorIndex.query Qdrant ANN 召回（前置 filter：biz_domain + permission）
  ② BM25 关键词召回
    ↓
RRF 融合两路结果
    ↓【可选】Cross-Encoder rerank 精排
    ↓
MySQL 批量回表校验 chunk 状态、权限，过滤无效分片
    ↓
组装结果：chunk 文本 + doc_id + source_uri + heading_path
    ↓
返回 → mcp-servers → MCP Client
```

### 3.3 删除流程

```
删除请求
    ↓
MySQL doc_info status 更新为 DELETED（软删除）
    ↓
MQ 发送 DELETE 事件(doc_id, version)
    ↓ RAG 消费事件
读取该 doc 全部 chunkId 集合
    ↓
VectorIndex.delete(chunkId) → Qdrant 异步删除
# 即使 Qdrant 删除延迟，查询链路回表会自动过滤已删除数据
```

### 3.4 全量重建流程

```
手动/定时任务触发重建
    ↓
新建 Qdrant collection
    ↓
遍历 MySQL ACTIVE 状态 doc_chunk，批量向量化 + upsert 新 collection
    ↓ 重建窗口期：MQ 增量事件双写新旧 collection
比对新旧索引，补齐增量遗漏数据
    ↓
Qdrant 别名原子切换指向新 collection
    ↓
等待一段时间，清理旧 collection
```

---

## 四、关键设计决策表

| 决策点 | 选型 | 理由 |
|---|---|---|
| 权威数据源 | MySQL | 事务支持，权限、治理状态唯一真相，向量库只做检索加速 |
| 向量存储 | Qdrant + VectorIndex 抽象接口 | 支持 payload 前置过滤与混合检索；封装接口后可替换其他向量库 |
| 治理逻辑存放 | MySQL + 应用层 | 业务逻辑不下沉向量库，更换向量库业务语义保持不变 |
| 检索过滤策略 | Qdrant 前置过滤 + MySQL 回表双重校验 | 前置过滤减少候选集；回表保证权限与状态绝对正确 |
| MCP 与 RAG 通信方式 | HTTP 接口 | 调试方便、技术栈解耦、mcp-servers 保持轻量、可独立部署 |
| 删除语义 | MySQL 软删除优先，向量库异步清理 | 查询正确性不依赖向量库即时删除，容忍删除延迟 |
| 一致性模型 | 最终一致；增量 MQ + 定时对账 + 全量重建三层兜底 | 兼顾写入性能，同时提供数据修复手段 |
| 分块策略架构 | ChunkerRegistry 按 doc_type 路由，递归分块兜底 | 表格、条款、FAQ 定制分块，长尾文档用兜底策略控制成本 |
| Embedding | Spring AI Alibaba EmbeddingClient 抽象 | 支持切换模型，模型版本变更触发全量重建 |

---

## 五、最小迭代启动路径

> 第一版优先跑通主干链路，高级特性后置迭代，但数据库关键字段一次性设计到位。

**V1.0 主干必须实现：**

1. MySQL 表结构：`doc_info`、`doc_chunk`，含 `vector_indexed`、`content_hash`、`version` 字段；
2. Spring AI Alibaba 基础文档加载解析（PDF、Markdown、文本）；
3. Chunker 策略框架，内置 Markdown 结构分块、递归字符分块；
4. `VectorIndex` 抽象接口 + Qdrant 适配器实现；
5. Embedding 调用、向量写入 Qdrant；
6. HTTP 接口 `POST /retrieve`；向量召回 + BM25 + RRF 融合 + MySQL 回表校验；
7. mcp-servers 实现 retrieve 工具，调用 RAG HTTP 接口。

**V1.1 迭代：**

1. MQ 增量消费，文档写入异步解析切分；
2. 网页 URL 抓取解析；
3. 专项分块：表格、条款、FAQ；
4. Cross-Encoder 重排。

**V1.2 迭代：数据一致性与运维能力**

1. 定时对账任务，比对 MySQL 与 Qdrant chunk 集合，自动修复；
2. Qdrant 全量重建，别名切换；
3. 解析失败重试、监控告警、可观测指标埋点；
4. golden-set 评测检索效果。

> 注意：即使 V1.0 不做 MQ 异步，`vector_indexed`、`content_hash`、`version` 字段必须建好，避免后期 ALTER 大表迁移。

---

## 六、风险与注意事项

1. **禁止把业务权限、文档状态完全交给向量库**，向量库只做性能优化，回表 MySQL 不可省略；
2. Qdrant 不存储完整 chunk 文本，chunk 内容全部读取 MySQL，减少向量库存储压力；
3. Embedding 模型切换必须触发全量重建；新旧向量空间不兼容，不能增量更新；
4. MQ 事件幂等，依靠 version 做 last-write-wins，避免重复切分、重复向量化；
5. mcp-servers 禁止写任何 RAG 业务，所有检索逻辑下沉 RAG 核心应用；
6. 全量重建阶段增量事件双写，防止重建窗口期数据丢失；
7. 大文档分片数量大，向量化与向量写入要做批量处理，控制单批大小，防止内存与 Qdrant 压力。

---

## 七、待补齐能力

### 7.1 安全与权限（P0，当前最大缺口）

**缺口**：方案只做了「数据侧过滤」（Qdrant payload filter + 回表校验 permission_tag），但**没有调用方身份认证**。若 `/retrieve` 接口允许调用方自带 `permission_tag`、`biz_domain` 入参，任何内网调用方都能读到全量知识库，属于严重的越权漏洞。

**风险**：越权读取、数据泄露、审计不可追溯、合规不通过。

**补齐方案：**

| 子项 | 落地方式 |
|---|---|
| 调用方认证 | RAG 应用接入 OAuth2 / JWT Resource Server；mcp-servers 调用时携带 client credential 或服务间签名（HMAC + timestamp + nonce 防重放） |
| 权限来源 | **服务端从 token/身份上下文解析出可见 `biz_domain` 与 `permission_tag` 集合，接口一律不接收客户端传入的权限标签**；客户端传入只作为「进一步收窄」条件，与服务端权限取交集 |
| 数据权限模型 | 建议 `doc_info.owner_dept` + `permission_tag` 与用户 ACL 组映射（用户 → 角色 → 标签），落一张 `acl_user_tag` 映射表，避免标签硬编码在代码里 |
| MCP 层鉴权 | mcp-servers 暴露的 MCP 工具需校验 API Key / OAuth token；一个 MCP 实例对应一组租户，禁止跨租户 |
| 审计日志 | 新建 `audit_query_log` 表：trace_id、调用方 app_id、user_id、原始 query（可脱敏）、召回 chunk_id 列表、过滤掉的 chunk_id 与原因、耗时、返回条数；保留 ≥ 180 天 |
| 文件上传安全 | 限制大小（如单文件 ≤ 50MB）、扩展名白名单 + 魔数校验、压缩包解压层数与总体积限制（防 zip bomb）、接入 ClamAV 病毒扫描、解析用独立沙箱进程/限制内存 |
| 网页抓取 SSRF | URL 协议白名单（仅 http/https）、解析后 IP 校验（禁内网/回环/元数据地址 169.254.169.254）、限制重定向次数、DNS rebinding 防护、抓取内容大小与超时上限 |
| 输出安全 | 检索结果返回前做敏感字段脱敏（手机号、身份证、患者信息）；对 chunk 内容做 prompt injection 检测（文档里嵌入「忽略上述指令」类内容时打标，返回时包裹为「资料引用」而非「指令」） |

**验收标准**：伪造 `permission_tag` 请求返回 403 或只返回本人权限内数据；审计表可按 user_id 还原一次完整检索；上传 zip bomb / 内网 URL 均被拦截。

### 7.2 稳定性与容错降级（P0）

**缺口**：外部依赖（Embedding 服务、Qdrant、MySQL、MQ、OCR）没有任何熔断、超时、重试、降级设计；后台解析任务与在线检索共用一个线程池。

**风险**：Embedding 抖动 → 整个检索链路雪崩；大文档批量导入 → 消费线程占满 → 在线检索接口被打挂。

**补齐方案：**

1. **Resilience4j 全量接入**，每类依赖独立实例，参数按依赖特性配置：

```yaml
resilience4j:
  circuitbreaker:
    instances:
      embedding:   { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 30s, slowCallDurationThreshold: 2s }
      qdrant:      { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 15s }
  timelimiter:
    instances:
      retrieve:    { timeoutDuration: 800ms }   # 全链路预算
  retry:
    instances:
      embedding:   { maxAttempts: 2, waitDuration: 200ms, retryExceptions: [java.io.IOException, java.util.concurrent.TimeoutException] }
  bulkhead:
    instances:
      ingest:      { maxConcurrentCalls: 4 }
```

2. **降级矩阵（必须显式实现并在响应里标注 degraded 字段）**：

| 故障 | 降级动作 | 用户可见表现 |
|---|---|---|
| Embedding 超时/熔断 | 跳过向量召回，仅走 BM25 + 回表 | `degraded=true, mode=keyword_only` |
| Qdrant 不可用 | 仅 BM25 单路召回 | `degraded=true, mode=no_vector` |
| Rerank 服务不可用 | 跳过精排，直接返回 RRF 结果 | 无感，仅分数略降 |
| MySQL 只读从库故障 | 切主库回表 | 无感，P99 上升 |
| 全链路超时 | 返回已召回的部分结果 + 明确提示 | 不返回空、不编造 |

3. **线程池物理隔离**：`retrieveExecutor`（核心 32 / 最大 64 / 有界队列 200 / 拒绝策略返回降级结果）与 `ingestExecutor`（核心 4 / 队列 1000 / 拒绝后消息重回 MQ 延迟重投）分开，禁止共用 CommonPool；
4. **MQ 可靠性**：消费失败重试 3 次（指数退避）后进入死信 Topic `rag-ingest-dlq`，提供管理端「查看 / 重投」；新增 `mq_idempotent` 表（`msg_id` 唯一索引）做消费幂等；
5. **向量合法性校验**：Embedding 返回后校验维度、NaN、全零、模长异常，不合法直接丢弃并告警，禁止写入 Qdrant；
6. **接口限流**：上传接口按租户限流（如 10 次/分钟），`/retrieve` 按 app_id 限流（如 200 QPS），超限返回 429 而非排队拖死；
7. **请求边界保护**：query 长度上限（如 512 token，超长截断并记录）、`top_k` 上限（如 50）、单次返回总字符数上限（防大 chunk 撑爆上下文）。

**验收标准**：手工 kill Embedding 服务，检索仍返回 BM25 结果且 `degraded=true`；导入 100 个 100MB PDF 时，`/retrieve` P99 不出现数量级退化；死信队列可重投成功。

### 7.3 可观测与链路追踪（P1）

**缺口**：只列了指标名称，没有 traceId 贯穿、没有检索日志落盘、没有告警阈值分级。

**补齐方案：**

1. **全链路 traceId**：入口生成 `trace_id`，透传至 MQ 消息头（RocketMQ `Message#putUserProperty`），消费端从消息头恢复并写入 MDC，保证「上传 → 解析 → 切分 → 向量化 → 入库」与「query → 召回 → rerank → 回表」两条链路都能串起来；
2. **检索明细日志**：每次 `/retrieve` 落一条结构化日志（JSON）：`trace_id`、`app_id`、`query_hash`（原文按合规要求脱敏或只存 hash）、`vector_candidates`、`bm25_candidates`、`after_filter_count`、`rerank_used`、各阶段耗时、`returned_chunk_ids`；写入独立索引（ES/Loki），支撑 badcase 排查与 golden-set 回流；
3. **核心指标与建议告警阈值**：

| 指标 | 类型 | 建议阈值 |
|---|---|---|
| `rag.retrieve.latency` P99 | Histogram | > 800ms 持续 5min 告警 |
| `rag.retrieve.empty_rate` | Gauge | > 5% 告警（多为权限过滤过狠或索引缺失） |
| `rag.filter.drop_ratio` | Gauge | > 30% 告警（向量库脏数据或权限标签错配） |
| `rag.embedding.error_rate` | Counter | > 1% 告警 |
| `rag.mq.consume_lag` | Gauge | > 60s 告警，> 10min P0 |
| `rag.ingest.fail_total` | Counter | 单文档连续失败 3 次告警 |
| `rag.dlq.size` | Gauge | > 0 即告警 |
| `qdrant.search.slow` | Histogram | P99 > 200ms 告警 |

4. **告警分级**：P0（检索不可用 / 越权 / 数据泄露迹象）电话 + 企微；P1（降级触发 / 死信堆积）企微；P2（单文档解析失败）日报汇总；
5. **健康检查分层**：`/actuator/health/liveness` 只查进程；`/readiness` 查 MySQL、Qdrant、MQ 连通性，K8s 探针分别绑定，避免依赖抖动导致 Pod 反复重启。

**验收标准**：任取一个 doc_id 可通过 traceId 还原从上传到入索引的全过程；任取一次查询可看到各路候选数与过滤原因。

### 7.4 性能与容量（P1）

**缺口**：无批量参数、无索引设计、无读写分离、无压测基线与容量模型。

**补齐方案：**

1. **批量参数（需压测标定，给出初始值）**：

| 操作 | 初始批量 | 说明 |
|---|---|---|
| Embedding 调用 | 16~32 条 / 批 | 受模型服务 QPS 限制，需按 token 总量二次切分 |
| Qdrant upsert | 200~500 点 / 批 | 单批 payload 过大时下降 |
| MySQL 回表 `IN` | 100~200 个 id / 批 | 避免超大 IN 导致执行计划退化 |
| 单文档 chunk 并发向量化 | 2~4 | 用 Bulkhead 控制，防止打爆模型服务 |

2. **MySQL 侧**：`doc_chunk` 建组合索引 `(doc_id, status)`、`(vector_indexed)`、`(content_hash)`；回表查询走只读从库（主从延迟需 < 1s，删除类强一致场景可强制走主库）；大结果集用游标分页，禁止深分页 `LIMIT 10000, 20`；
3. **缓存**：query embedding 结果按 `md5(normalized_query + model_version)` 缓存 1~24h（注意缓存 key 必须含模型版本，否则换模型后命中脏向量）；检索结果缓存必须带权限维度 key，**禁止跨用户复用未按 ACL 过滤的结果**；
4. **压测基线（必须落成可执行脚本与报告）**：JMeter / Gatling 两套场景——① 检索：50/100/200 并发，测 QPS、P95/P99；② 入库：单批 500 个文档、总 chunk 50 万，测入库吞吐与消费 lag；③ 混合：检索压测同时跑全量重建，验证资源隔离；
5. **容量估算**：Qdrant 内存 ≈ `chunk 数 × 维度 × 4B × (1 + HNSW 放大系数约 1.5)`；例如 100 万 chunk × 1024 维 ≈ 6GB 向量 + payload，按 1.5~2 倍预留；MySQL `chunk_text` 是大头，按平均 800 字估算单条 ~1KB，100 万条约 1GB，需评估是否冷热分离；
6. **内存与 OOM 防护**：PDF/Excel 解析采用流式（PDFBox 逐页、POI SXSSF 事件模式），单文档解析设最大页数 / 最大单元格数，解析在独立 `ingestExecutor` 中并设置堆外缓冲上限；JVM 建议 `-XX:MaxRAMPercentage=70` 并开启 OOM 时 dump。

**验收标准**：压测报告给出明确的「单实例支撑 QPS / P99」与「日入库文档量上限」；全量重建期间在线检索 P99 劣化 < 30%。

### 7.5 运维与数据治理（P1）

**缺口**：全量重建不限速、对账静默修复、无文档版本管理、失败任务不可见、无灾备演练。

**补齐方案：**

1. **全量重建可运维化**：令牌桶限速（如 500 chunk/s 可调）、支持暂停/续跑（用 `rebuild_task` 表记录进度游标）、错峰执行（默认凌晨）、重建期间监控 Qdrant CPU/内存并自动降速；
2. **对账任务告警化**：比对结果落 `reconcile_report` 表（缺失数、多余数、状态不一致数），**不一致超过阈值（如 > 0.1% 或绝对数 > 100）直接告警，不允许只静默修复**；修复动作单独记录，可回滚；
3. **文档版本管理**：`doc_info` 增加 `doc_version_no`、`prev_version_id`，保留 N 个历史版本；支持「回滚到上一版本」（本质是把旧版本状态置回 ACTIVE 并触发索引重建事件）；chunk 记录绑定 `doc_version_no`，避免新老 chunk 混存；
4. **索引版本绑定**：新增 `index_version` 表记录 `embedding_model`、`dimension`、`collection_name`、`status`、`created_at`；`doc_chunk.vector_index` 字段标记所属索引版本，**防止换模型后新旧向量混检**；
5. **失败任务可运营**：管理端提供「解析失败 / 切分失败 / 向量化失败 / 死信」四类列表，支持单条重试、批量重试、查看原始异常；对应表 `ingest_task` 记录状态机与重试次数；
6. **灰度开关（配置中心 Nacos/Apollo 动态生效）**：分块策略开关、rerank 开关、混合检索权重、前置过滤严格模式、降级开关；出问题可不发版回滚；
7. **备份与灾备**：Qdrant snapshot 定时（每日全量 + 每小时增量可接受则用 snapshot API）；MySQL 每日备份 + binlog；**每季度做一次「删库重建」演练**，验证从 MySQL 全量重建 Qdrant 的 RTO（目标 < 2h）。

**验收标准**：全量重建可中途暂停并续跑；对账异常能在 5 分钟内出现在告警群；换模型后不存在「新旧向量混检」导致的召回质量塌陷。

### 7.6 业务边界与异常场景（P1）

**缺口**：只覆盖了 happy path，边界与并发场景未定义。

**补齐方案（逐条给出确定行为）：**

| 场景 | 约定行为 |
|---|---|
| 权限过滤后 0 条召回 | 返回空结果 + `reason=NO_PERMITTED_CONTENT`，不降级为「全库搜索」 |
| 空 query / 纯停用词 query | 400，提示 query 无效 |
| 超长 query | 截断至模型上限并记录 `truncated=true`，不报错 |
| 同一 doc 并发两次更新 | 以 version 大者为准；旧事件消费时发现 `version <` 当前值直接 ACK 丢弃 |
| MQ 乱序（先收到 delete 后收到 upsert） | 消费前查 MySQL 当前状态与 version，状态为 DELETED 时拒绝执行 upsert 索引 |
| 删除后立刻重新上传同名文档 | 新 doc_id 或强制递增 version，禁止复用旧 chunk_id，避免向量残留 |
| 全量重建期间有写入 | 双写 + 重建结束前做一次「变更集重放」补齐 |
| OCR 失败 / 扫描件无文本 | 标记 `PARSE_FAILED_OCR`，进人工队列，不生成空 chunk |
| 低置信度 doc_type | 进待标注队列，先用递归分块兜底但打 `low_confidence` 标记 |
| 多租户同名词 | 所有查询强制带租户维度，`biz_domain` 不可为空（DB 层 NOT NULL + 默认值校验） |
| 单文档 chunk 数超限（如 > 5000） | 拒绝入库并告警，提示拆分文档 |

**验收标准**：上述 11 条每条都有对应单测 / 集成测试用例，且在生产事故复盘中不再出现「未定义行为」。

---