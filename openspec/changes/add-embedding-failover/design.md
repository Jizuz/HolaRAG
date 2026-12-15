# Design

## Context

现状是「一模型一索引一 bean」：

```
RetrievalOrchestrator(vectorIndex: VectorIndex, keywordIndex, embeddingProvider: QueryEmbeddingProvider)
ChunkVectorWriter(embeddingProvider, vectorIndex, chunkRepository)
RetrievalConfig.embeddingProvider() -> new HttpEmbeddingProvider(dashscope.*)
```

`VectorIndex` 在构造时绑定了一个 collection 与一个维度，`QueryEmbeddingProvider` 在构造时绑定了
一个模型。两者的**向量空间必须一一对应**，但这个约束在现有代码里没有任何表达——
它只是「碰巧」成立，因为全系统只有一个模型。

本地 Ollama `qwen3-embedding:0.6b` 的实测事实（本次变更前已验证）：

- 输出 **1024 维**，与百炼 `text-embedding-v3` 维度相同；
- 但**向量空间不同**——`text-embedding-v3` 与 `qwen3-embedding` 的余弦相似度不可比；
- OpenAI 兼容端点 `/v1/embeddings` 可用（`data[0].embedding`，与既有解析逻辑完全一致）；
  原生端点 `/api/embeddings` 返回**空向量数组**，不可用；
- 延迟：首次加载约 2s，热调约 60ms（`/v1/embeddings`）。

因此「1024 维相同」是个陷阱：只要让备用模型去查主模型的 collection，
系统不会报错，只会让召回静默变差——正是本项目反复强调的最难排查故障形态。

## Goals / Non-Goals

**Goals**

- 查询侧：主通道不可用时自动切备用通道，且**绝不跨空间混查**。
- 入库侧：分片向量在全部启用通道上落库，单通道故障不阻塞入库。
- 运维侧：备用索引可从权威源回填，覆盖率可查——「容灾是否真的就绪」必须可回答。
- 兼容：既有 `dashscope.*` 配置零改动即可运行。

**Non-Goals**

- 不做异构模型（如 bge vs qwen）的自动择优。
- 不做 rerank。
- 不引入配置中心（Nacos/Apollo）动态切通道——通道顺序先由配置文件决定。

## Decisions

### D1：引入 `VectorChannel`，把「模型 ↔ 向量空间 ↔ collection」的绑定显式化

```java
public interface VectorChannel {
    String id();          // 通道标识（日志/指标/审计）
    int dimension();      // 通道向量维度
    float[] embed(String query);   // 失败抛异常，由编排器切下一通道
    VectorIndex index();            // 与本通道向量空间严格匹配的索引
}
```

**为什么不直接把两个集合塞进编排器**：一旦 `embed()` 与 `query()` 分开传，
编排器就可能拿 A 模型的向量查 B 模型的 collection——这正是要杜绝的错误。
把二者绑在一个对象里，**错误在类型层面不可表达**。

`VectorChannel` 定义在 `rag-core`（编排器与写入器都要用），
具体实现用 `SimpleVectorChannel`（core）：由 `HttpEmbeddingProvider` 与 `QdrantVectorIndex` 组装，
在 `rag-web` 的 `RetrievalConfig` 里装配。

### D2：查询侧「首个可用通道胜出」，不做跨通道融合

```java
for (VectorChannel channel : channels) {
    if (budgetExhausted()) { break; }
    try {
        float[] v = channel.embed(query);
        hits = channel.index().query(v, topK, filter);
        source = channel.id();
        break;                       // 首个成功即止
    } catch (RuntimeException e) {
        log.warn("[Retrieval] 向量通道不可用，切下一通道 channel={} reason={}", channel.id(), e.getMessage());
    }
}
```

**为什么不融合**：不同空间的相似度分数不可比，RRF 融合跨空间排名毫无意义。
故障转移的语义是「备胎上场」，不是「两队同场竞技」。

**降级语义**：命中非首位通道 -> `degraded=true`，并在 `vector_source` 中标出实际通道。
这让「主通道已挂、正在用备胎」成为可告警的状态，而不是静默的正常运行。

### D3：每通道独立容错实例，注解改为程序化取实例

既有 `HttpEmbeddingProvider` 用注解 `@CircuitBreaker(name="embedding")`，
实例名写死。多通道需要每通道一个实例（云通道 150ms 超时，本地通道 3s 超时）。

**决策**：改为程序化从 Spring 自动装配的 `CircuitBreakerRegistry` / `RetryRegistry` 取实例，
实例名由通道配置给出（如 `embedding` / `embeddingOllama`）。

- 取到的实例**仍然由 `application.yml` 的 `resilience4j.*.instances.*` 配置**，
  与注解方案的配置来源一致，运维心智不变；
- 避免 SpEL 求值通道名的坑（`#{}` 需注入 bean，配置类里做不自然）；
- 单元测试可直接注入 `CircuitBreakerRegistry.ofDefaults()`，不依赖 Spring 上下文。

**保留原有语义**：无鉴权通道（本地 Ollama）允许空 api-key——但**不发** `Authorization` 头；
要求鉴权的通道维持「无 key 不发请求」的既有规则。

### D4：入库侧按通道写，任一通道成功即不阻塞；全失败才向上传播

```java
for (VectorChannel channel : channels) {
    try {
        vector = channel.embed(content);
        validate(vector, channel.dimension());
        channel.index().upsertBatch(points);
        state.markIndexed(chunkId, channel.id());
        anySuccess = true;
    } catch (RuntimeException e) {
        if (isPrimary(channel)) throw e;      // 主通道失败 -> 消息不确认 -> 重投
        log.warn("[VectorWriter] 备用通道写入失败，保留待回填 channel={}", channel.id());
    }
}
if (!anySuccess) throw ...;                  // 全部失败 -> 消息不确认 -> 重投
```

**为什么备用通道失败不抛**：备用通道是「尽力而为」的冗余。若它失败就抛，
一个长期不可用的本地 Ollama 会把**整条入库链路**永久堵死（消息无限重投 -> 死信）——
为了一个还没轮到上的备份，牺牲了主链路。

**为什么主通道失败要抛**：主通道是当前生效的向量索引，缺失即召回空洞。
且既有语义（写入失败向上传播 -> 消息不确认 -> 重投）必须保留。

**兜底**：备用通道的缺口由 `chunk_vector_state` 表记录 + `VectorIndexRebuilder` 回填任务补齐。

### D5：通道级写入状态表（`chunk_vector_state`）

```sql
CREATE TABLE chunk_vector_state (
    chunk_id   CHAR(36)     NOT NULL,
    channel_id VARCHAR(64)  NOT NULL,
    indexed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (chunk_id, channel_id)
);
```

`doc_chunk.vector_indexed` 保持原义（「已写入向量库」），不改成多列——
它是权威源侧的单值标记，改为多值会波及既有对账与回表逻辑。
通道级细节下沉到新表：`vector_indexed=1` 但某备用通道缺失的组合，
正是回填任务要处理的场景。

### D6：备用索引回填任务（`VectorIndexRebuilder`）

镜像既有的 `KeywordIndexRebuilder`（ES 全量重建）：从权威源（MySQL `doc_chunk`）
读生效分片 -> 用目标通道的模型算向量 -> 校验 -> 批量写入该通道的 collection。

**这是本变更里最容易被忽略、但最关键的一环**：
启用备用通道的当天，它的 collection 是空的。此时若主通道故障，
故障转移会切到一个空索引——**返回 0 条，比不做容灾更糟**（用户以为"没查到"，实则"没数据"）。
所以「启用备用通道」必须是「启用备用通道 + 回填 + 覆盖率达标」三步，缺一不可。

回填幂等（按 chunkId 覆盖），可重复执行；进度与失败沿用 `rebuild_task` 表的既有形态。

### D7：启动期按通道核对 collection 实际维度

既有校验只比对两个配置项（`dashscope.dimension` vs `qdrant.embedding-dimension`），
管不住「collection 实际维度与配置不符」。新增读取 collection 实际维度（`GET /collections/{name}`）：

- collection 不存在 -> 按通道维度创建（`ensureCollection`）；
- 实际维度 != 通道声明维度 -> **主通道 fail fast**（与既有 fail-fast 意图一致：
  启动即失败好过运行期反复被拒）；**备用通道禁用并告警**（备用不可用不应拖垮启动）；
- Qdrant 本身不可达 -> 主通道 fail fast，备用通道禁用并告警。

### D8：配置结构与兼容垫片

```yaml
embedding:
  channels:
    - id: dashscope          # 顺序即优先级
      base-url: ${DASHSCOPE_BASE_URL:https://dashscope.aliyuncs.com/compatible-mode/v1}
      api-key: ${DASHSCOPE_API_KEY:}
      require-api-key: true
      model: ${DASHSCOPE_EMBEDDING_MODEL:text-embedding-v3}
      dimension: ${QDRANT_EMBEDDING_DIMENSION:1024}
      collection: ${QDRANT_COLLECTION:hola_rag_chunk}
      timeout-millis: ${DASHSCOPE_EMBEDDING_TIMEOUT_MS:150}
      enabled: true
    - id: ollama
      base-url: ${OLLAMA_BASE_URL:http://127.0.0.1:11434/v1}
      api-key: ${OLLAMA_API_KEY:}
      require-api-key: false          # 本地无鉴权
      model: ${OLLAMA_EMBEDDING_MODEL:qwen3-embedding:0.6b}
      dimension: ${OLLAMA_EMBEDDING_DIMENSION:1024}
      collection: ${QDRANT_COLLECTION_FALLBACK:hola_rag_chunk_ollama}
      timeout-millis: ${OLLAMA_EMBEDDING_TIMEOUT_MS:3000}
      enabled: ${OLLAMA_EMBEDDING_ENABLED:true}
```

**兼容**：保留 `dashscope.*` 作为垫片——`embedding.channels` 未配置时，
按旧配置合成一个主通道（collection 取 `qdrant.collection-name`，维度取 `qdrant.embedding-dimension`）。
既有部署（含只设环境变量的部署）**零改动**。

`DASHSCOPE_*` 环境变量名保持不变，运维的部署脚本不需要跟着改。

### D9：响应与审计新增 `vector_source`

`RetrieveResponse` 与 `audit_query_log` 增加 `vector_source`（通道标识）。
既有字段（`mode` / `degraded`）语义不变，仅新增。

**为什么必须落审计**：「主通道长期挂着、一直用备用」这件事，
只有在审计与指标里能按通道聚合，才会被发现。只在日志里打是发现不了的。

### D10：实施中发现的既有 P0 缺陷同批修复

回填任务依赖「按分片标识批量读权威源」与「定时任务互斥锁」，两条链路一跑就暴露出既有缺陷：

1. **批量 `IN (?)` 不展开**：`JdbcTemplate` 不会把 `IN (?)` + 数组参数改写成多个占位符，
   实测抛 `Parameter index out of range`。**单参数时恰好不报错**——所以既有测试
   （永远只查 1 条）全都通过，而线上「一次召回 N 条」必然 500。
   修复：新增 `InClause.placeholders(n)` 显式生成占位符，三处调用点同步修正。
2. **`shedlock` 表从未建表**：`JdbcTaskLock` 依赖它，但建表脚本从未落地 →
   `tryLock` 抛「表不存在」→ 被吞掉 → 返回 false → **所有定时任务静默跳过**。
   修复：补 `V10__task_lock_table.sql`。
3. **锁不互斥**：原判据是「`locked_at` 与本次尝试时间差 < 1 秒」，
   相隔不到 1 秒的两个实例都像「刚写入」→ 同时进入任务。
   修复：改判「读回的 `locked_until` 是否等于本次写入的到期时间」，
   并把时间戳先截断到毫秒（`TIMESTAMP(3)` 会对超出精度的部分四舍五入，
   不对齐会出现「明明抢到了却判定没拿到」）。

> **为什么这三处不拆成独立变更**：它们不是「顺手优化」，而是**容灾链路的必经之路**——
> 回填填不满则故障转移切到空索引；锁不互斥则多实例并发重建向量索引。
> 拆开反而会让「容灾已就绪」这句话不成立。

## Risks / Trade-offs

| 风险 | 缓解 |
|---|---|
| 备用索引未回填 -> 故障转移返回空 | 回填任务 + `chunk_vector_state` 缺口可查；启用通道的检查项写进部署清单 |
| 双写放大写入成本与延迟 | 备用通道失败不阻塞；通道可 `enabled: false` 关停；分片级双写是 O(1) 次额外调用 |
| 本地推理慢于云 API | 独立超时（3s）与熔断实例；本地通道不重试（重试只会放大延迟） |
| 通道配置写错（维度/collection 配串） | 启动期按 collection 实际维度核对；配置即契约，collection 名与通道 id 绑定约定 |
| `vector_indexed` 单值与多通道语义张力 | 明确其含义为「已写入至少一个向量库」；通道级细节在 `chunk_vector_state` |

## Migration Plan

1. **默认不变**：不配置 `embedding.channels` 时行为与今天完全一致（垫片合成单通道）。
2. **灰度启用**：配置 `embedding.channels`（云 + 本地两通道），启动 -> 日志可见两通道就绪
   -> 跑 `VectorIndexRebuilder` 回填本地通道 collection -> 核对覆盖率。
3. **演练**：停掉主通道（或把它的 api-key 置空）-> 验证检索切到 `vector_source=ollama`
   且 `degraded=true` -> 恢复主通道。
4. **告警接入**：对 `degraded=true` 且 `vector_source != 主通道` 的比例设阈值告警。

## Open Questions

- 备用通道的覆盖率巡检是否要做成定时任务并接告警？本次只交付重建任务与状态表，
  定时巡检留给运维接入。
- 是否需要「按通道统计召回质量」以判断备用模型的召回是否可接受？
  需要 golden-set 评测支撑，超出本次范围。
