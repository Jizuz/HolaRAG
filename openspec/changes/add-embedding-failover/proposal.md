# Proposal

## Why

HolaRAG 的向量通路只有一个 Embedding 模型（百炼 `text-embedding-v3`），且它是**公有云单点**：
模型服务不可用、限流、或 api-key 失效时，整条向量召回直接消失，检索只能退化为 BM25 关键词通路——
表现为「召回率莫名下跌」而非报错。本地 Ollama 已就绪 `qwen3-embedding:0.6b`，
但当前架构**没有任何位置能容纳第二个模型**：`RetrievalOrchestrator` 只认一个
`QueryEmbeddingProvider` + 一个 `VectorIndex`，`ChunkVectorWriter` 只写一个 collection。

更棘手的是：**不同模型的向量空间不同，即使维度同为 1024 也不能混用一个 collection**。
这意味着「加个备用模型顶替」在当前结构下要么不可行，要么会静默产出错召回
（跨空间做余弦相似度不报错，只让召回率无声下滑），比直接失败更难排查。

## What Changes

- **引入「向量通道」（VectorChannel）抽象**：一个通道 = 一个 Embedding 提供方
  + 与其向量空间严格匹配的一个 Qdrant collection。通道按配置顺序组成容灾链。
- **查询侧故障转移**：主通道不可用时按顺序切到下一通道；**用哪个通道的向量就查哪个通道的
  collection**（杜绝跨空间混查）。切到备用通道时标注 `degraded=true` 并返回 `vectorSource`。
- **入库侧双写**：分片向量按通道分别计算、分别写入各自 collection，并按通道记录写入状态
  （新表 `chunk_vector_state`）。
- **备用索引冷启动与回填**：备用通道启用后其 collection 初始为空——**空备份索引上的故障转移
  比没有容灾更危险**（切过去返回 0 条）。必须提供从权威源回填的通道级重建任务，
  以及「备用索引覆盖率」这一可观测信号。
- **每通道独立容错实例**：本地推理比云 API 慢一个量级（Ollama 首调约 2s、热调约 60ms），
  不能沿用云通道的 150ms 超时。熔断/重试/超时按通道独立配置。
- **启动期空间校验**：核对 Qdrant collection 的**实际维度**与通道声明维度；
  不一致即拒绝启用该通道（主通道 fail fast，备用通道禁用并告警）。
- **配置结构**：新增 `embedding.channels[]`（有序列表）；保留 `dashscope.*` 作为兼容垫片
  （未配置新列表时按旧配置合成主通道），既有部署零改动即可运行。

> **无破坏性变更**：检索接口路径与既有返回字段语义（`mode` / `degraded`）不变，
> 仅**新增** `vector_source` 字段；既有配置项继续生效。

## Capabilities

### New Capabilities

- `embedding-failover`: 向量通路多通道容灾契约——通道与向量空间的一一对应、查询侧故障转移、
  入库侧双写、备用索引回填与覆盖率可观测。

### Modified Capabilities

- `vector-index`: 分片向量的写入与删除需覆盖**全部启用通道**（各自 collection），而非单一索引。
- `dependency-resilience`: 保护实例由「每类依赖一个」细化为「**每个 Embedding 通道一个**」，
  本地通道的超时与熔断阈值独立于云通道。
- `retrieval-api`: 检索响应**新增** `vector_source` 字段标注实际生效的向量通道；
  审计记录同步落该字段。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-core/vector` | `VectorChannel`（通道抽象）；`QdrantVectorIndex` 增加 collection 实际维度读取 |
| `rag-core/retrieval` | `RetrievalOrchestrator` 改为按通道顺序故障转移；`RetrievalResult` 增加 `vectorSource` |
| `rag-web/config` | `EmbeddingProperties` 改为 `embedding.channels[]`；`DashscopeProperties` 兼容垫片 |
| `rag-web/embedding` | `HttpEmbeddingProvider` 支持按通道独立熔断/重试/超时与「免鉴权」通道；`EmbeddingVectorChannel` |
| `rag-web/ingest` | `ChunkVectorWriter` 多通道写入；`ChunkVectorDeleter` 多通道删除；`VectorChannelStateRepository`（通道级写入状态）；`VectorIndexRebuilder`（通道级回填） |
| `rag-web/db` | `V5__embedding_failover.sql`：`chunk_vector_state` 表 + `audit_query_log.vector_source` 列 |

**受影响的行为**

- 检索响应新增 `vector_source` 字段（既有字段语义不变，向后兼容）。
- 写入失败语义细化：**全部通道失败**才向上传播（消息重投）；单通道失败不阻塞入库，
  由回填任务补齐——否则一个长期不可用的备用通道会把入库链路永久堵死。
- 依赖 `resilience4j.circuitbreaker.instances.embedding*` / `timelimiter.instances.embedding*` /
  `retry.instances.embedding*` 新增本地通道实例（`embeddingOllama`）。

**外部依赖**

- 本地 Ollama（`http://127.0.0.1:11434/v1`，OpenAI 兼容协议），无鉴权。
- Qdrant 新增一个 collection（默认 `hola_rag_chunk_ollama`，1024 维）。

**实施过程中发现并修复的既有 P0 缺陷**（与容灾同批落地，因为它们直接卡住容灾链路）：

| 缺陷 | 影响 | 修复 |
|---|---|---|
| 批量 `IN (?)` + 数组参数不展开 | **回表在召回 ≥2 条时直接抛异常**（检索接口 500）；授权组查询同理（多组用户的可见范围计算失败） | 新增 `com.holarag.core.sql.InClause`，按数量显式生成 `IN (?, ?, ...)`；三处调用点同步修正 |
| `shedlock` 锁表从未建表 | 所有依赖定时任务互斥锁的任务（含既有 PENDING 补偿扫描）**静默跳过**，一次也没执行过 | 补 `V10__task_lock_table.sql` |
| 定时任务锁不互斥 | 相隔不到 1 秒的两个实例会**同时**抢到锁 → 并发执行破坏性任务 | 改用「本次写入的 `locked_until` 与读回值完全一致」判定归属；时间戳先截断到毫秒（避免 TIMESTAMP(3) 舍入导致误判） |
| Embedding 重试永不生效 | 配置的 `retryExceptions: [java.io.IOException]` 永远匹配不上（异常被包成 `EmbeddingException`） | 新增 `EmbeddingTransportException` 表达「可重试」，配置指向它 |

**未纳入本次范围**

- Cross-Encoder rerank（README §1.4 D4，仍默认关闭）。
- 跨供应商的**异构模型**容灾链（需要为每种模型空间各建 collection + 全量回填，
  本次只落地「同链路多通道」这一可泛化的骨架）。
- 备用通道的定时覆盖率巡检告警（本次提供重建任务与状态表，告警规则留待运维接入）。
