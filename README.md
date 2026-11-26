# RAG技术架构文档.md

## 文档概述

### 1.1 目标

基于 **Spring AI Alibaba** 自研企业级RAG引擎，参考权威源+向量索引分离架构；MySQL作为业务权威数据源，Qdrant作为向量检索存储，MCP‑Servers作为上层工具调用薄包装层；实现文档解析、分块、向量化、混合检索、权限管控、增量同步、全量重建、MCP工具对外服务整套能力。

>
> 核心架构原则：**MySQL是权威源，Qdrant是可替换ANN向量索引层，mcp‑servers为轻量包装层，RAG核心应用独立部署**。

### 1.2 技术栈基线

| 组件 | 选型说明 |
| --- | --- |
| 核心框架 | Spring AI Alibaba（文档加载、Embedding、Prompt、AI模型对接） |
| 业务数据库 | MySQL 8.0（文档元数据、Chunk元数据、权限、治理状态、内容哈希） |
| 向量数据库 | Qdrant，通过自定义`VectorIndex`接口封装，便于未来替换为Milvus等 |
| 消息队列 | RocketMQ / RabbitMQ，用于增量文档同步事件 |
| 对象存储 | MinIO（存储原始文档文件，MySQL只维护对象key元数据） |
| API通信 | Spring WebFlux/WebMvc，HTTP接口；MCP协议对外提供retrieve工具 |
| 检索增强 | Qdrant稠密向量检索 + BM25关键词检索 + RRF融合 + Cross‑Encoder重排 |
| 工具层 | mcp‑servers，仅MCP协议适配，不包含任何RAG业务逻辑 |

### 1.3 约束与设计目标

1. **数据权威在MySQL**：向量库仅保存用于检索的最小集合：chunk_id、向量、过滤标签；完整chunk内容、权限、状态全部落MySQL。
2. **向量库可插拔**：全部向量操作封装`VectorIndex`抽象接口，业务代码不直接依赖Qdrant SDK。
3. **最终一致性模型**：增量MQ消费 + 定时对账校验 + 全量重建三层兜底；向量库删除允许异步延迟，查询依靠MySQL回表做最终正确性校验。
4. **权限前置+回表双重校验**：Qdrant payload携带业务域、权限标签做前置过滤；检索结果必须回表MySQL再次校验状态与权限，防止向量库脏数据泄露。
5. **分层部署**：RAG核心应用独立部署；mcp‑servers为薄代理，仅做MCP协议与RAG HTTP接口的转换。

---

## 一、系统整体组成

### 1. Spring‑Boot RAG核心应用（独立部署，Spring AI Alibaba）

>
> 整个RAG业务逻辑全部在此服务，对内提供HTTP检索接口，**不直接暴露MCP协议给客户端**。
> 职责：

1. 文档解析、多格式加载、网页抓取、内容清洗；
2. 文档分块：可插拔Chunker策略，按文档类型路由分块逻辑；
3. Spring AI Alibaba Embedding调用，模型版本管理；
4. 向量索引抽象层实现（Qdrant适配器）；
5. 双路召回、RRF融合、Cross‑Encoder重排检索编排；
6. MySQL元数据CRUD、权限校验、状态治理；
7. MQ事件消费，增量索引更新；
8. 定时对账任务、全量重建任务；
9. 对外HTTP接口：`POST /retrieve`检索接口、文档写入接口、管理接口。

### 2. mcp‑servers 轻量包装层（独立服务）

>
> **无任何RAG业务逻辑，纯协议适配层**

- 对外暴露MCP协议工具 `retrieve(query, top_k, biz_domain?)`
- 内部是HTTP客户端（WebClient）调用RAG核心应用的`POST /retrieve`接口
- 将RAG返回结果转换为MCP工具返回格式，保留来源引用信息（doc_id、uri、章节路径）
- 处理超时、降级；RAG核心服务故障返回明确错误，禁止自行编造检索答案

### 3. MySQL（权威数据源）

存储：

1. 文档主表：doc_id、原始文件对象key、文档类型doc_type、业务域biz_domain、permission_tag权限标签、status状态(PENDING / ACTIVE / DELETED)、content_hash文档指纹、版本version。
2. chunk分片表：chunk_id主键、doc_id外键、chunk内容文本、doc_type、heading_path章节路径、chunk_strategy使用的分块策略、biz_domain、permission_tag、content_hash分片指纹、`vector_indexed`布尔标记是否完成向量入库、version版本号。

>
> 所有权限、删除状态、治理状态以MySQL为准；向量库仅用于加速召回。

### 4. Qdrant（VectorIndex实现）

>
> 只存检索最小数据集：`chunk_id`、向量vector、payload过滤标签集合（biz_domain、permission_tag），**不存储完整chunk文本内容**

- 利用Qdrant payload filter做前置业务域、权限过滤；
- 支持稠密向量检索，支持Qdrant原生混合检索（稠密+稀疏BM25 + RRF）；
- 实现自定义`VectorIndex`接口：upsert、delete、query；
- collection支持别名机制，用于全量重建时原子切换索引。

### 5. MQ 增量同步通道

- 文档新增/更新/删除写入MySQL后，发送MQ事件；事件携带doc_id、version、operation(UPSERT/DELETE)
- RAG核心应用消费MQ事件驱动解析、分块、向量化、向量库更新；
- 事件携带版本号，消费者实现last‑write‑wins幂等处理。

### 6. 对象存储 MinIO（可选）

存储PDF、Word等原始文件；MySQL只保存对象存储key，不保存原始大文件。

---

## 二、核心功能详细设计

### 2.1 文档写入、解析与清洗

基于Spring AI Alibaba DocumentLoader做扩展，扩展多格式支持。

1. 支持输入源：本地文件上传、MinIO文件引用、网页URL链接；
2. 解析能力：PDF（内置OCR兜底）、Word、Markdown、纯文本、Excel/CSV；网页URL：网页抓取 → 正文提取，过滤导航栏、广告、页脚，输出Markdown；
3. 内容清洗：空白字符标准化，去除页眉页脚，特殊非法字符过滤；
4. 指纹去重：文档级别content_hash；chunk分片级别content_hash，避免重复入库；
5. 写入流程：文档解析完成后写入MySQL文档主表 status=PENDING；发送MQ UPSERT事件；等待消费者异步处理。>
> 解析失败：标记数据库状态，记录异常日志，支持重试，接入告警。

### 2.2 可插拔分块Chunker框架

设计统一接口`Chunker`，参考Spring AI Alibaba DocumentSplitter做二次封装。

```
public interface Chunker {
    List<Chunk> split(DocumentRaw document, ChunkerContext context);
    String getSupportDocType();
}
```

- 策略注册层：`ChunkerRegistry`，根据`doc_type`路由选择对应分块器；低置信度文档类型进入待人工标注队列。
  内置分块实现：

1. Markdown结构感知分块：识别标题层级，每个chunk注入父级heading_path；
2. 条款文档分块：按条款编号切分；
3. FAQ分块：一问一答完整作为一个chunk；
4. 代码文档：AST解析，按函数、类切分；
5. 表格专项切分：保留行列结构，记录父文档指针；
6. 递归字符分块：通用叙事文本兜底策略。

每个Chunk输出携带元数据：`chunk_strategy`、`doc_type`、`heading_path`、`biz_domain`、`permission_tag`、`content_hash`，全部存入MySQL chunk表。

### 2.3 向量化与VectorIndex抽象层

#### 2.3.1 Embedding模型管理

基于Spring AI Alibaba EmbeddingClient；支持多模型版本配置；更换Embedding模型版本，触发提示全量重建向量索引。

#### 2.3.2 VectorIndex抽象接口（关键，实现向量库可替换）

```
public interface VectorIndex {
    // 写入或更新分片向量
    void upsert(String chunkId, float[] vector, Map<String,Object> filterTags);
    // 删除分片
    void delete(String chunkId);
    // 查询，返回候选chunkId列表
    List<IndexRecord> query(float[] vector, int topK, Map<String,Object> filter);
}
```

- `QdrantVectorIndex`实现该接口；业务代码不直接依赖Qdrant SDK；后续切换Milvus仅新增实现类。
- filterTags包含：biz_domain、permission_tag，同步存入Qdrant payload用于前置过滤。

### 2.4 检索链路设计（核心查询链路）

>
> 接口：`POST /retrieve` RAG核心应用内部接口，供mcp‑servers调用。

1. 用户query入参，Spring AI Alibaba EmbeddingClient生成查询向量；
2. **双路召回**
    - 通路1：调用`VectorIndex#query` Qdrant ANN向量检索，传入biz_domain、permission前置过滤，返回候选chunkId集合，取topK*2扩大候选池；
    - 通路2：BM25关键词召回（可以使用Qdrant内置稀疏BM25，或MySQL FTS）；
3. **RRF融合排序**：两路召回结果使用Reciprocal Rank Fusion融合分数；
4. 可选：Cross‑Encoder重排，对融合候选集做精排；
5. **MySQL回表校验（不可跳过）**：批量`WHERE chunk_id IN (...)`查询chunk表，校验：
    - chunk所属文档状态为ACTIVE，非DELETED；
    - 再次校验permission_tag权限；
    - 过滤软删除、未生效分片；>
   > 即使向量库召回脏数据，回表直接丢弃，保证业务正确性。
6. 组装返回结果：chunk文本内容、doc_id、来源URI、heading_path章节路径、分数；返回给mcp‑servers。

>
> 设计要点：Qdrant前置过滤用于减少候选数量，MySQL回表作为最终真相源。

### 2.5 数据同步与一致性

#### 2.5.1 新增/更新（增量）

```
文档上传/更新 → 解析清洗 → MySQL文档表 status=PENDING
→ MQ发送UPSERT事件{doc_id,version}
→ RAG消费MQ事件
→ ChunkerRegistry选择策略切分得到Chunk列表
→ 写入MySQL chunk表，vector_indexed=false
→ Embedding生成向量
→ VectorIndex.upsert(chunkId,vector,filterTags)
→ 更新MySQL chunk记录 vector_indexed=true
```

幂等：事件携带version版本号；消费时对比chunk表version，新才处理，旧版本直接丢弃。

#### 2.5.2 删除流程

```
删除请求 → MySQL文档主表 status=DELETED（软删除）
→ MQ发送DELETE事件{doc_id,version}
→ RAG消费事件，获取该doc_id全部chunkId，调用VectorIndex.delete
```

>
> 向量库删除允许异步延迟；**查询链路MySQL回表会过滤DELETED数据，向量库没删干净不会影响业务正确性**。

#### 2.5.3 全量重建索引（解决模型切换、向量库损坏、数据漂移）

1. 手动/定时触发全量重建任务；
2. 创建全新Qdrant collection；
3. 遍历MySQL所有状态ACTIVE有效chunk；批量向量化，批量upsert写入新collection；
4. **重建窗口期增量双写**：MQ增量事件同时写入旧collection与新collection；
5. 重建完成，做数据比对补齐遗漏分片；
6. 使用Qdrant别名原子切换：业务流量切向新collection；
7. 延迟一段时间后清理旧collection。

#### 2.5.4 三层一致性兜底策略

1. MQ增量事件：正常业务数据流；
2. **定时对账任务**：定时比对MySQL有效chunk_id集合 和 Qdrant中chunk_id集合；找出缺失、多余、状态不一致分片，自动修复；
3. **全量重建**：对账无法修复时兜底手段。

### 2.6 MCP‑Servers工具层

工具定义 `retrieve(query: string, top_k?: int, biz_domain?: string)`
处理逻辑：

1. MCP Client发起tools/call调用retrieve；
2. mcp‑servers内部WebClient调用RAG核心应用`POST /retrieve`；
3. 将RAG返回的chunk列表转换MCP协议工具结果；完整携带来源引用信息；
4. 设置HTTP超时；RAG应用不可用返回错误，**禁止本地伪造检索结果**。

>
> 重要：mcp‑servers不能嵌入解析、分块、向量逻辑，仅代理转发。

### 2.7 可观测性与监控告警

1. 业务指标
    - MQ消费延迟、MQ消息积压告警；
    - 文档解析失败数、切分失败数，支持重试告警；
    - MCP工具调用：耗时统计、错误率；
    - 检索链路耗时：向量化、向量召回、BM25、rerank、回表各个阶段埋点；
    - Qdrant前置过滤之后候选数量监控，告警过滤过狠导致召回不足；
2. 检索效果评估：维护golden‑set测试数据集，定时跑批计算召回率、命中率，评估RAG效果；
3. Spring Boot Actuator暴露健康检查；接入Prometheus + Grafana。

### 2.8 数据库表关键字段约束（第一版就要实现，避免后续迁移）

文档主表（doc_info）关键字段

| 字段 | 说明 |
| --- | --- |
| doc_id | 主键 |
| object_key | MinIO原始文件key |
| doc_type | 文档类型 |
| biz_domain | 业务域标签 |
| permission_tag | 权限标签，多标签存储json |
| status | PENDING / ACTIVE / DELETED |
| content_hash | 文档指纹 |
| version | 版本号 |

Chunk分片表（doc_chunk）关键字段

| 字段 | 说明 |
| --- | --- |
| chunk_id | 主键 |
| doc_id | 关联文档id |
| chunk_text | 分片完整文本 |
| doc_type | 文档类型 |
| heading_path | 章节路径 |
| chunk_strategy | 使用的分块策略名称 |
| biz_domain | 业务域 |
| permission_tag | 权限标签 |
| content_hash | 分片指纹 |
| vector_indexed | 布尔，是否写入向量库 |
| version | 分片版本号 |

>
> 即使第一版暂不实现全量重建，`vector_indexed`、`content_hash`、`version`必须提前设计。

---

## 三、完整业务流程图

### 3.1 文档写入流程图

```
文档/URL输入
    ↓
解析加载（Spring AI Alibaba DocumentLoader扩展）+清洗
    ↓
文档content_hash指纹去重
    ↓
写入MySQL doc_info status=PENDING
    ↓
发送MQ UPSERT事件(doc_id,version)
    ↓ RAG核心应用消费MQ事件
按doc_type获取对应Chunker策略执行切分
    ↓
写入doc_chunk表 vector_indexed=false
    ↓
Spring AI Alibaba EmbeddingClient生成向量
    ↓
VectorIndex.upsert 写入Qdrant
    ↓
更新doc_chunk vector_indexed=true
```

### 3.2 查询检索流程

```
MCP Client
    ↓ MCP协议 tools/call retrieve
mcp‑servers（轻量代理层）
    ↓ HTTP POST /retrieve
RAG核心应用
    ↓
query文本向量化 EmbeddingClient
    ↓
并行执行：
  ① VectorIndex.query Qdrant ANN召回（前置filter biz_domain+permission）
  ② BM25关键词召回
    ↓
RRF融合两路结果
    ↓【可选】Cross‑Encoder rerank精排
    ↓
MySQL批量回表校验chunk状态、权限，过滤无效分片
    ↓
组装结果：chunk文本 + doc_id + source_uri + heading_path
    ↓
返回 → mcp‑servers → MCP Client
```

### 3.3 删除流程

```
删除请求
    ↓
MySQL doc_info status更新为DELETED（软删除）
    ↓
MQ发送DELETE事件(doc_id,version)
    ↓ RAG消费事件
读取该doc全部chunkId集合
    ↓
VectorIndex.delete(chunkId) → Qdrant异步删除
# 即使Qdrant删除延迟，查询链路回表会自动过滤已删除数据
```

### 3.4 全量重建流程

```
手动/定时任务触发重建
    ↓
新建Qdrant collection
    ↓
遍历MySQL ACTIVE状态doc_chunk，批量向量化+upsert新collection
    ↓ 重建窗口期：MQ增量事件双写新旧collection
比对新旧索引，补齐增量遗漏数据
    ↓
Qdrant别名原子切换指向新collection
    ↓
等待一段时间，清理旧collection
```

---

## 四、关键设计决策表

| 决策点 | 选型 | 理由 |
| --- | --- | --- |
| 权威数据源 | MySQL | 事务支持，权限、治理状态唯一真相，向量库只做检索加速 |
| 向量存储 | Qdrant + VectorIndex抽象接口 | 支持payload前置过滤，支持稠密稀疏混合检索；封装接口可替换其他向量库 |
| 治理逻辑存放 | MySQL + Spring‑AI‑RAG应用层 | 业务逻辑不下沉向量库，更换向量库业务语义保持不变 |
| 检索过滤策略 | Qdrant前置过滤 + MySQL回表双重校验 | 前置过滤减少向量检索候选集；回表保证权限与状态绝对正确，向量库脏数据不影响结果 |
| MCP与RAG通信方式 | HTTP接口 | 调试方便，技术栈解耦，mcp‑servers保持薄，和RAG应用独立部署 |
| 删除语义 | MySQL软删除优先，向量库异步清理 | 查询正确性不依赖向量库即时删除，容忍向量库删除延迟 |
| 一致性模型 | 最终一致性；增量MQ + 定时对账 + 全量重建三层兜底 | 兼顾写入性能，同时提供数据修复手段 |
| 分块策略架构 | 策略注册ChunkerRegistry，按doc_type路由，通用递归分块兜底 | 针对表格、条款、FAQ等文档定制分块，长尾文档用兜底策略控制开发成本 |
| Embedding | Spring AI Alibaba EmbeddingClient抽象 | 支持切换不同Embedding模型，模型版本变更触发全量重建 |

---

## 五、最小迭代启动路径（落地优先级）

>
> 第一版本优先跑通主干链路，部分高级特性后置迭代，但数据库关键字段一次性设计到位。

**V1.0主干必须实现：**

1. MySQL表结构：doc_info、doc_chunk，`vector_indexed`、`content_hash`、version字段；
2. Spring AI Alibaba基础文档加载解析（PDF、Markdown、文本）；
3. Chunker策略框架，内置Markdown结构分块、递归字符分块；
4. VectorIndex抽象接口 + Qdrant适配器实现；
5. Embedding调用、向量写入Qdrant；
6. HTTP接口 `POST /retrieve`；实现Qdrant向量召回 + BM25 + RRF融合 + MySQL回表校验；
7. mcp‑servers实现retrieve工具，调用RAG HTTP接口；

**V1.1迭代（第一版上线后迭代）：**

1. MQ增量消费，文档写入异步解析切分；
2. 网页URL抓取解析；
3. 专项分块：表格、条款、FAQ；
4. Cross‑Encoder重排；

**V1.2迭代：数据一致性与运维能力**

1. 定时对账任务，比对MySQL与Qdrant chunk集合，自动修复；
2. Qdrant全量重建，别名切换；
3. 解析失败重试、监控告警、可观测指标埋点；
4. golden‑set评测检索效果。

>
> 注意：即使V1.0不做MQ异步，数据库表`vector_indexed`、`content_hash`、version字段必须建好，避免后期ALTER大表迁移。

---

## 六、风险与注意事项

1. **禁止把业务权限、文档状态完全交给向量库**，向量库只做性能优化，回表MySQL不可省略；
2. Qdrant不存储完整chunk文本，chunk内容全部读取MySQL，减少向量库存储压力；
3. Embedding模型切换必须触发全量重建；新旧向量空间不兼容，不能增量更新；
4. MQ事件幂等，依靠version版本号做last‑write‑wins，避免重复切分重复向量化；
5. mcp‑servers禁止写任何RAG业务，所有检索逻辑下沉RAG核心Spring Boot应用；
6. 全量重建阶段增量事件双写，防止重建窗口期数据丢失；
7. 大文档分片数量大，向量化、向量写入要做批量处理，控制单批大小，防止内存与Qdrant压力。