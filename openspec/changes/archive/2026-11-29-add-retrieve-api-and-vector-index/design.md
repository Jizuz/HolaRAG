# Design

## Context

- 写入侧已闭环（上传 → 事务消息 → 解析 → 切分 → 落库 → 索引事件），分片带 `vector_indexed=0` 等待向量写入。
- `rag-core/vector/VectorIndex` **只有接口**：`query(vector, topK, filter)`，既无实现也无写入/删除能力；
  `rag-core/keyword/EsKeywordIndex` 是关键词通路的完整实现（ES 8.15.3，本机可达 ✓）。
- `RetrievalOrchestrator` 已实现双路召回 + RRF 融合 + 降级矩阵，但**无人调用**（无 HTTP 入口）。
- `ChunkRecord` 定义了却无人回表；`audit_query_log` 表已建、始终为空。
- 环境事实：ES 9200 ✓、RocketMQ 8081 ✓、**Qdrant 6333 不可达**（容器无端口映射，真实数据在另一个已停止的容器里，本次不动它）。
- 鉴权与可见范围已就绪（`GatewayAuthFilter` + `GatewayIdentityResolver`），可直接被检索接口复用。

## Goals / Non-Goals

**Goals**

- 补齐稠密向量通路，使检索具备「两路召回 + 融合 + 回表校验」的完整形态；
- 让**权限过滤只有一处构造、两路共用**，从结构上消除「一路漏过滤」的可能；
- 让每次检索可审计。

**Non-Goals**

- 不实现 Embedding 模型服务（只接入调用位，不可用即降级）；
- 不实现重排、全量重建、对账；
- 不引入新的三方库。

## Decisions

### D1：Qdrant 走 REST API，不引入官方 gRPC 客户端

**选择**：用既有 Apache HttpClient 直接调 Qdrant REST（`PUT /collections/{c}/points`、
`POST /collections/{c}/points/search`、`POST /collections/{c}/points/delete`）。

**否决方案：官方 `io.qdrant:client`**——它会引入 gRPC + protobuf + netty 全家桶（约 20MB 传递依赖），
而本项目当前只用到 Qdrant 的四个 REST 端点，收益与体积不成比例。

**代价**：REST 的 JSON 编解码要自己写（过滤条件翻译）。**换来的是**：可用 JDK 内置 HTTP 服务器
当夹具做完整单测，不需要真实 Qdrant 也在本地跑（Qdrant 本就不可达）。

**替换成本**：只影响适配器内部——`VectorIndex` 接口不变，将来换 gRPC 客户端不触碰调用方。

### D2：过滤条件只有一个构造器，两路共用同一份 Map

`VisibilityFilterFactory` 把 `Visibility` 翻译成 `Map<String, Object>`：

| 过滤字段 | 取值 | 语义 |
|---|---|---|
| `tenant_id` | 单值 | 精确匹配（强隔离） |
| `biz_domain` | 集合 | 任一命中（用户在多个组时可见多个域） |
| `permission_tag` | 集合 | 任一命中（OR） |
| `acl_group` | 集合 | 任一命中（组间 OR） |

同一个 Map 原样喂给 `VectorIndex.query` 与 `KeywordIndex.search`。
**结构上杜绝「一路漏过滤」**：没有第二处构造点。

**空集合怎么办**：向量/ES 的 `terms` 用空数组表达「无限制」，会让无权分片进候选池。
因此**空集合一律不加该过滤条件**，由回表校验兜底剔除——与 ES 适配器既有注释一致。

**AND 语义为什么不建模**：Qdrant 无「数组包含全部」算子，AND 只能靠「组」承载
（README §2.4.1 反模式警告）。

### D3：回表校验是最后一道闸门，顺序不可换

召回 → 按 chunk_id 查 MySQL → 校验 `status='ACTIVE'`、`version` 与权限 → 取正文返回。

**为什么不信任索引里的内容**：ES 与 Qdrant 都是**可重建的派生索引**，权威源始终是 MySQL。
索引里可能残留已失效分片（失效与删除之间有窗口），也可能有旧版本正文。
**最终返回的正文只来自 MySQL**。

**权限二次校验的必要性**：前置过滤是「尽力」，回表是「必须」——
过滤条件构造错了、或索引里混入了脏数据，回表都能挡住。

### D4：Embedding 走可插拔 HTTP 提供者，不可用即降级

`QueryEmbeddingProvider` 已是函数式接口；本变更加入 HTTP 实现（对接内网 Embedding 服务，
请求体/响应体按 OpenAI 兼容形态）。服务不可用时抛异常 → `RetrievalOrchestrator` 现有逻辑
捕获并降级为关键词通路，响应标注 `mode=keyword_only` + `degraded=true`。

**为什么不内置向量模型**：模型与推理资源属部署形态问题（README §1.4 D3），
塞进应用会让镜像与显存需求失控。

### D5：检索审计写失败不影响检索结果

审计在检索完成后单独写；写失败只记日志，**不回滚检索结果**。
反过来（审计失败 → 拒绝返回）会让审计表变成检索的可用性单点。

**审计内容**：trace_id、调用方 app_id、user_id、tenant_id、query（按需脱敏）、query_hash、
两路候选数、回表存活数、被剔除的 chunk_id 与原因、返回 chunk_id 列表、耗时、降级标记与实际通路。

**不写**：任何令牌/凭证明文；原始 query 的落库遵循脱敏策略（`query_text` 可空 + `query_hash` 必填）。

### D6：`/retrieve` 的响应形态与状态码

- `POST /api/v1/retrieve`，body：`{"query": "...", "topK": 10}`；`topK` 受上限保护（默认 50）。
- 成功 `200`：`{"chunks":[{chunkId, docId, content, headingPath, score}], "mode": "...", "degraded": false}`。
- 身份缺失 `401`（由网关过滤器拦截）；参数非法 `400`；内部错误 `500`。
- **响应不含无权内容**：所有内容都经过回表校验。

### D7：Qdrant payload 字段与 ES 索引字段保持同名同义

两路索引的 payload/mapping 字段名一致（`chunk_id`/`doc_id`/`version`/`tenant_id`/`biz_domain`/`permission_tag`/`acl_group`），
过滤条件才能原样复用。这也是 README §2.4.1「两路过滤条件必须同构」的落地前提。

## Risks / Trade-offs

- **[Qdrant 不可达时向量通路无法验证]** → 适配器用 JDK HTTP 服务器做夹具单测（过滤翻译、请求体、响应解析）；
  真实 Qdrant 的集成测试按「不可用即跳过」处理，与 ES 既有做法一致。
- **[REST 适配器与官方客户端行为可能有细微差异]** → 只用四个稳定端点；集合创建、点写入、搜索、删除，
  均为 Qdrant 长期稳定的接口；替换时接口不变。
- **[回表查询是 N+1]** → 按 chunk_id 批量 `IN` 查询（单次往返），不做逐条查。
- **[Embedding 服务不可用会持续产生降级流量]** → 响应中的 `degraded` 与 `mode` 供监控采集；
  README §7.3 的指标埋点属后续变更。
- **[索引里可能残留已失效分片]** → 回表剔除（不是错误，是设计）；对账任务清理属 V1.2。
- **[审计表写入成为隐性依赖]** → 审计失败只记日志，不影响检索结果（D5）。

## Migration Plan

1. **向量适配器**：新增 `QdrantVectorIndex` + `VectorIndex` 接口补齐写入/删除；
   集合按 `index_version` 的维度创建。
2. **过滤与回表**：`VisibilityFilterFactory` + `ChunkRepository` + `RetrievalService`。
3. **接口与审计**：`RetrieveController` + `AuditRepository`；鉴权复用既有网关过滤器。
4. **装配与配置**：`RetrievalConfig` + `application.yml`（qdrant / embedding / retrieval 参数）。

**回滚**：关闭 `/api/v1/retrieve` 路径（网关豁免列表加回）即可停止对外服务；
既有写入链路与索引数据不受影响。

**部署注意**：`/api/v1/retrieve` 依赖 Qdrant 与 Embedding 服务；
两者任一不可用时接口仍可用（降级为关键词通路），但**关键词通路也依赖 ES**。
