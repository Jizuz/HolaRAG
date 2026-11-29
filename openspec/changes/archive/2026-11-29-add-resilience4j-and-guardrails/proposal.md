# Proposal

## Why

README §7.2 是标着 **P0** 的稳定性缺口，至今基本没动：
外部依赖（Embedding / Qdrant / ES / MySQL）**没有任何熔断、超时、重试、舱壁**——
Embedding 抖一下，整条检索链路就跟着雪崩；一次宽查询能把 ES 集群打满；
一个异常向量（NaN / 全零 / 维度不符）写进 Qdrant，会让召回静默失真。

这些不是「优化项」而是「上线前必须有」：检索链路一旦对外暴露，
没有超时与熔断就没有可承诺的 P99，没有向量校验就没有可承诺的召回质量。

## What Changes

- **接入 Resilience4j，每类依赖独立实例**：`embedding` / `qdrant` / `keyword` / `mysql` /
  `retrieve` / `ingest` 各自独立配置熔断、超时、重试与舱壁，互不影响——
  ES 抖动不能连带把 Embedding 的熔断器打开。
- **全链路 800ms 预算**：检索各阶段共享一个截止时间，预算耗尽时**返回已召回的部分结果**
  并标注降级，**不返回空、不编造**（README §7.2 降级矩阵）。
- **向量合法性校验**：Embedding 返回后校验维度、NaN/Inf、全零、模长，
  不合法的**丢弃并告警**，禁止写入 Qdrant；查询向量同样受检。
- **请求边界保护**：query 长度上限（超长截断并记录）、单次返回总字符数上限
  （防大 chunk 撑爆上游上下文）；`top_k` 上限已实现。
- **关键词通路强制租户条件**：ES 查询必须携带 `tenant_id` 等值条件，
  无租户条件的宽查询一律拒绝——防止一条漏传过滤的请求拖垮集群。

> **无破坏性变更**：既有接口路径、表结构、返回结构均不变；
> 新增的均为「边界收紧」，正常路径行为不变。

## Capabilities

### New Capabilities

- `dependency-resilience`: 外部依赖的熔断、超时、重试与舱壁契约——每类依赖独立实例、
  全链路时间预算、预算耗尽时的部分结果语义。
- `retrieval-guardrails`: 检索链路的输入与输出边界契约——向量合法性校验、
  请求长度与返回体量上限、关键词通路的租户强制条件。

### Modified Capabilities

无。既有 `retrieval-api` / `vector-index` / `keyword-retrieval` 的要求均不变——
本变更是给它们加上「边界与保护」，不是改变它们的行为契约。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-core/vector` | `VectorValidator`（维度/NaN/全零/模长校验） |
| `rag-core/keyword` | `EsKeywordIndex` 强制租户条件 |
| `rag-core/retrieval` | 检索截止时间（deadline）传递与预算耗尽的降级 |
| `rag-web/config` | `ResilienceConfig`（各依赖实例与 AOP 装配） |

**改动代码**

- `rag-web/pom.xml`：新增 `resilience4j-spring-boot3` 与 `spring-boot-starter-aop`。
- `application.yml`：按 README §7.2 的参数落地各依赖实例。
- `HttpEmbeddingProvider` / `QdrantVectorIndex` / `EsKeywordIndex` / `ChunkRepository`：
  挂上对应实例的注解。
- `RetrievalService`：引入截止时间与部分结果语义。

**依赖**：新增 `resilience4j-spring-boot3`（含熔断/超时/重试/舱壁模块）与
`spring-boot-starter-aop`（注解代理）。

**数据**：不新增表、不新增列。

**明确不在本变更范围**

1. **接口限流**（上传按租户、检索按 app_id → 429）——需要跨实例共享的限流存储，
   属另一变更；
2. **PENDING 补偿扫描**（§7.2 第 4 项第三道兜底）——属 V1.2 运维能力；
3. **重排服务**（默认关闭，配置开关控制）——属 V1.1。
