# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。
> 每组自带该组所需的测试与文档，验证方式写在任务描述里。

## 1. 通道抽象与配置

- [x] 1.1 定义 `VectorChannel`（`rag-core`）：`id` / `dimension` / `embed` / `index`，
  把「模型 ↔ 向量空间 ↔ collection」的绑定固定在一个对象上（验证：核心层可表达双通道）
- [x] 1.2 **【红】** 编写 `EmbeddingPropertiesTest`：`embedding.channels[]` 可绑定；
  通道顺序即优先级；`require-api-key=false` 的通道允许空 key（验证：先红）
- [x] 1.3 实现 `EmbeddingProperties`（prefix `embedding`，含 `channels` 列表）
  与 `DashscopeProperties` 兼容垫片：未配置 `channels` 时按 `dashscope.*` + `qdrant.*`
  合成单主通道（验证：1.2 用例转绿；旧配置零改动行为不变）
- [x] 1.4 `HttpEmbeddingProvider` 支持按通道独立熔断/重试/超时（程序化取
  `CircuitBreakerRegistry` / `RetryRegistry` 实例）与「免鉴权通道」（验证：单测覆盖两种通道）

## 2. 查询侧故障转移

- [x] 2.1 **【红】** 编写 `VectorChannelFailoverTest`：主通道 Embedding 失败时切备用通道，
  且**备用通道的向量只查备用通道的 collection**（跨空间混查必须不可能发生）；
  全部通道失败时降级为关键词；切到备用通道时 `degraded=true` 且 `vectorSource` 标注通道（验证：先红）
- [x] 2.2 改造 `RetrievalOrchestrator`：按通道顺序尝试，首个可用通道胜出，
  不做跨通道融合（跨空间相似度不可比）；`RetrievalResult` 增加 `vectorSource`（验证：2.1 用例转绿）
- [x] 2.3 响应与审计透出 `vector_source`：`RetrieveResponse` / `RetrievalOutcome` /
  `audit_query_log.vector_source`（验证：单测与迁移脚本就位）

## 3. 入库侧多通道写入

- [x] 3.1 **【红】** 编写 `ChunkVectorWriterChannelTest`：分片向量写入全部启用通道；
  备用通道失败不阻塞入库且状态留缺口；全部通道失败时向上传播（消息不确认）（验证：先红）
- [x] 3.2 改造 `ChunkVectorWriter` 与 `ChunkVectorDeleter` 为多通道；新增
  `chunk_vector_state` 表与 `VectorChannelStateRepository` 记录通道级写入状态
  与缺失分片（验证：3.1 用例转绿）
- [x] 3.3 **【红】** 编写 `VectorIndexRebuilderTest`：从权威源回填指定通道；
  幂等可重复执行；缺失分片可列出（验证：先红）
- [x] 3.4 实现 `VectorIndexRebuilder`（镜像 `KeywordIndexRebuilder` 的形态），
  使「启用备用通道」可从权威源把其 collection 填满（验证：3.3 用例转绿）

## 4. 装配、启动期校验与配置

- [x] 4.1 `RetrievalConfig` 装配多通道：每通道一个 `QdrantVectorIndex`（各自 collection 与维度）
  与一个 `EmbeddingVectorChannel`（验证：上下文可启动）
- [x] 4.2 启动期按通道核对 collection **实际维度**：不一致则主通道 fail fast、
  备用通道禁用并告警；collection 不存在则按通道维度创建（验证：单测覆盖三种分支）
- [x] 4.3 `application.yml` 落地 `embedding.channels[]`（云 + 本地 Ollama）与
  `resilience4j.*.instances.embeddingOllama` 独立实例（本地超时 3s、不重试）（验证：配置可绑定）
- [x] 4.4 **【红】** 编写 `OllamaEmbeddingIntegrationTest`：本地 Ollama 可用时，
  `/v1/embeddings` 返回 1024 维向量；不可用时用例跳过（验证：先红后绿）

## 5. 文档

- [x] 5.1 更新 README §2.3.1（Embedding 配置改为通道列表，含维度/空间隔离约束与
  兼容垫片说明）、§7.2 降级矩阵（补「向量通道故障转移」一行）、
  §2.4（响应新增 `vector_source`）（验证：README 与实现一致）
- [x] 5.2 README 补「启用备用通道的操作清单」：配置 -> 启动 -> 回填 -> 核对覆盖率 -> 演练
  （验证：清单可照做）

## 6. 顺带修复的既有 P0 缺陷（容灾链路的必经之路）

- [x] 6.1 修复**批量 `IN (?)` 不展开**：`JdbcTemplate` 在「`IN (?)` + 数组参数」下
  不会改写 SQL（实测 `Parameter index out of range`），单参数时恰好不报错，
  而「一次召回 N 条」是常态 → **回表在召回 ≥2 条时直接抛异常**。
  新增 `com.holarag.core.sql.InClause.placeholders(n)` 显式生成占位符，
  修正三处调用点：`JdbcChunkRepository.findByIds`、`JdbcAclRepository`（两处）、
  `JdbcChunkIndexSource.loadChunksByIds`（验证：新增多标识集成测试由红转绿）
- [x] 6.2 补 `shedlock` 锁表（`V10__task_lock_table.sql`）：建表脚本从未落地 →
  所有依赖定时任务互斥锁的任务（含既有 PENDING 补偿扫描）静默跳过、一次也没执行过
- [x] 6.3 修复定时任务锁**不互斥**：判据由「`locked_at` 与本次尝试时间差 < 1 秒」
  改为「读回的 `locked_until` 与本次写入的到期时间完全一致」；
  时间戳先截断到毫秒（`TIMESTAMP(3)` 舍入会导致误判「没拿到锁」）
  （验证：`JdbcTaskLockIntegrationTest` 覆盖「重复抢锁必须被拒」「释放后可再抢」）

## 7. 落地记录（实际实现）

- **通道抽象**：`VectorChannel` / `VectorEmbedder` / `SimpleVectorChannel` / `VectorChannels`（core），
  `VectorIndexRebuilder` / `VectorIndexRebuilders` / `VectorChannelState`（core），
  `VectorChannelStateRepository` / `VectorChannelBackfillTask`（web）。
- **兼容垫片**：`dashscope.*` 保留；`embedding.channels[]` 未配置时按旧配置合成单主通道。
  `DASHSCOPE_*` 环境变量名不变。
- **随仓内嵌的百炼 api-key 已移除**（既被封禁又属明文凭据）→ 改由环境变量注入；
  未注入时主通道直接失败并切到备用通道。
- **注解改程序化取实例**：`HttpEmbeddingProvider` 与 `QdrantVectorIndex` 的熔断/重试改为从
  `CircuitBreakerRegistry` / `RetryRegistry` 按名取——多通道下索引与 Provider 是运行时组装的
  普通对象（不是 Spring bean），注解式 AOP 会静默失效。
- **顺带修掉的既有缺陷**：原 `retryExceptions: [java.io.IOException]` 永远匹配不上
  （IOException 被包进 `EmbeddingException`），重试形同虚设；现以 `EmbeddingTransportException`
  表达「可重试」，配置指向它。
- **验证**：449 个单测/集成测试全绿（rag-core 220 / rag-mq 28 / rag-web 201）；
  新增 `VectorChannelFailoverIntegrationTest` 对**真实本机 Ollama + 真实 Qdrant**跑通
  「主通道 401 → 切备用 → 备用向量写入并召回命中」；
  `VectorChannelBackfillIntegrationTest` 对**真实 MySQL + Qdrant + Ollama**跑通
  「缺口 → 回填 → 通道级写入状态补齐」。
- **文档**：README §2.3.1（多通道容灾 + 启用操作清单）、§2.4（响应与写入语义）、
  §2.9（表清单）、§7.2（降级矩阵 + 指标 + 验收标准）。
