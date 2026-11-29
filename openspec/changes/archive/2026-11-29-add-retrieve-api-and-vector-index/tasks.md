# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。
> 每组自带该组所需的测试与文档，验证方式写在任务描述里。

## 1. 稠密向量索引适配器

- [x] 1.1 **【红】** 编写 `QdrantVectorIndexTest`（用 JDK 内置 HTTP 服务器作夹具，不依赖真实 Qdrant）：写入请求体含分片标识/版本/向量/权限字段；召回请求的过滤条件被翻译为 Qdrant 的 `match`/`any` 结构；数组字段用 `any`（任一命中）而**不是** `all`；响应中的分片标识与相似度被正确解析（验证：先红）
- [x] 1.2 实现 `QdrantVectorIndex`：集合创建（维度）、批量写入（按分片标识覆盖）、召回（按相似度降序）、按标识删除；过滤条件翻译与关键词通路**字段同名同义**（验证：1.1 用例转绿）
- [x] 1.3 补齐 `VectorIndex` 接口的写入与删除能力，并实现 `VectorPoint` 载荷模型（验证：接口实现可编译且 1.1 用例仍绿）

## 2. 权限过滤与回表校验

- [x] 2.1 **【红】** 编写 `VisibilityFilterFactoryTest`：可见范围翻译为过滤条件（租户单值、业务域/标签/组为集合）；**空集合不产出该过滤条件**（交由回表兜底）；调用方传入的权限标签不进入过滤条件（验证：先红）
- [x] 2.2 实现 `VisibilityFilterFactory`：产出两路共用的唯一一份过滤条件（验证：2.1 用例转绿）
- [x] 2.3 **【红】** 编写 `ChunkRepositoryIntegrationTest`（真实 MySQL）：按 chunk_id 批量回表返回正文、状态、版本、租户与权限字段；不存在的标识不返回行（验证：先红）
- [x] 2.4 实现 `ChunkRepository`：按标识批量回表（单次 `IN` 查询，不做 N+1）（验证：2.3 用例转绿）
- [x] 2.5 **【红】** 编写 `RetrievalServiceTest`：回表剔除「状态非生效」「版本不匹配」「权限不满足」的分片；返回正文取自权威源而非索引（验证：先红）
- [x] 2.6 实现 `RetrievalService`：召回 → 回表 → 校验 → 返回权威源正文（验证：2.5 用例转绿）

## 3. 检索接口与审计

- [x] 3.1 **【红】** 编写 `RetrieveControllerTest`（MockMvc 独立装配）：缺少最终用户身份 → 401；参数非法 → 400；正常检索 → 200 且响应含 `chunks`/`mode`/`degraded`；**响应不含调用方无权的内容**（验证：先红）
- [x] 3.2 实现 `RetrieveController`：`POST /api/v1/retrieve`，过滤条件来自服务端可见范围，`topK` 受上限保护（验证：3.1 用例转绿）
- [x] 3.3 **【红】** 编写 `AuditRepositoryIntegrationTest`（真实 MySQL）：一次检索写入 `audit_query_log`（用户、租户、候选数、存活数、被剔除分片、耗时、降级标记），且**记录中不含任何凭证明文**（验证：先红）
- [x] 3.4 实现 `AuditRepository` 与检索后的审计写入：**写入失败只记日志，不影响检索结果**（验证：3.3 用例转绿）
- [x] 3.5 实现 `HttpEmbeddingProvider`：调用内网 Embedding 服务（OpenAI 兼容形态）；服务不可用时抛异常，由编排器降级为关键词通路（验证：单测覆盖不可用场景）

## 4. 装配、端到端与文档

- [x] 4.1 装配 Spring Bean 与配置项：`RetrievalConfig`（向量索引、检索服务、Embedding 提供者、审计仓储）、`application.yml` 的 `qdrant`/`embedding`/`retrieval` 参数（验证：应用可启动；`/api/v1/retrieve` 受网关鉴权保护）
- [x] 4.2 端到端集成测试：写入侧产出的分片 → 向量写入 → 检索 → 回表校验 → 返回权威源正文；**无权用户的检索结果中不含越权内容**（验证：集成测试全绿）
- [x] 4.3 更新 README：补录检索侧实现说明（两路召回 / RRF / 回表校验 / 降级矩阵 / 审计）、`VectorIndex` 与 `KeywordIndex` 的过滤同构约束、部署依赖（Qdrant 与 Embedding 服务）（验证：README 与实现一致）

## Workflow follow-up

- **Embedding 服务本体**属部署形态问题（README §1.4 D3）：本变更只接入调用位，
  服务不可用时按既定降级矩阵处理，不编造结果。
- **Cross-Encoder 重排**属 V1.1：独立服务 + 配置开关，接入点在 `RetrievalService` 的融合之后。
- **向量全量重建与对账**属 V1.2：`vector_indexed` 标记与 `index_version` 表已就位，届时只补运维任务。
