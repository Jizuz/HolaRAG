# RAG 引擎技术架构文档

> 版本：v1.2（含评审修订：消除 BM25 落地自相矛盾、定义权限语义、补齐 chunk 生命周期、收口关键决策）
> 技术基线：Java 17 + Spring Boot 3 + Spring AI Alibaba + MySQL 8.0 + Qdrant + RocketMQ + MinIO
> 核心原则：**MySQL 是权威源，Qdrant 是可替换的 ANN 向量索引缝，mcp-servers 是轻量包装层，RAG 应用独立部署。**
>
> **阅读指引**：§1.4 是本次评审收口的五项关键决策，**开工前必须先确认**；§2 是施工级详细设计；§7 是缺口补齐方案，其中 P0 项已进入 V1.0 范围（见 §5）。

---

<!-- platform-doc:begin -->
> 📐 **平台定位**：平台的**检索引擎**——MySQL 权威源 + Qdrant 稠密 / ES BM25 关键词**双路召回** + 应用层 RRF 融合 + 权限模型 + 检索审计；经 mcp-servers 薄层对上层暴露，**知识库管理面由网关 R26 直达本服务**。
> 🧭 **上下游**：上游 = mcp-servers `:6400`（检索）/ Chatte `:6173`（管理面，经网关 R26）→ **本应用** → Qdrant `:6333` / ES `:9200` / MySQL `:3306` / RocketMQ `:9876`
> 🔌 **端口**：`:6300`（Nacos `rag-web`）｜ RocketMQ proxy `:8876` · MinIO `:9000`
> 📖 **平台全景**：[《万能医疗》· 平台技术架构总览](docs/万能医疗.md) ｜ 本应用：[§7 HolaRAG · RAG 引擎](docs/万能医疗.md#sec-holarag) ｜ [§2 端到端主流程](docs/万能医疗.md#sec-flows) ｜ [§9.2 权限模型](docs/万能医疗.md#sec-authz) ｜ [§13.1 端口表](docs/万能医疗.md#sec-ports)
> 🔗 **副本说明**：本仓 `docs/万能医疗.md` 为**同步副本**（唯一真源 `/Users/jizuz/WorkSpace/AI/万能医疗.md`，由 `AI/scripts/sync_platform_doc.py` 分发）——**请勿手改**，改动请改主文档后重新同步。
<!-- platform-doc:end -->

## 速览：架构 · 决策 · 启动 · 对接

> 本仓是**知识库引擎（RAG）**——YiBot 的 `search_knowledge_base` 工具与 Chatte 的知识库后台
> 都**经 DubheHub 网关**打到本引擎（`/rag/api/*`）。本 README 是施工级架构文档，
> 下面四件事先看这里，细节按 § 索引。

| 想了解 | 在本文档的位置 |
| --- | --- |
| **架构设计** | §1.1 目标 / §1.3 约束与设计目标 → §2 施工级详细设计 → §「工程形态」（模块划分 / 依赖基线 / 表结构管理）→ §「系统分层架构」图 |
| **关键设计思路** | §1.4 **本次评审收口的五项关键决策**（开工前必须先确认）→ §7 缺口补齐方案（P0 项已进入 V1.0 范围） |
| **启动流程** | 本文「启动流程（速查）」→ §「本地启动」（依赖服务 / RocketMQ 主题 / ES+IK 镜像 / 构建启动 / 验证） |
| **对接方法** | 本文「对接方法（速查）」→ §2.11 知识库管理面接口 → §7.1.1 身份与权限上下文 |

### 在平台中的位置

```
Chatte :6173 ─┐                                  ┌───────────────────────────────┐
               ├─► DubheHub APISIX :6080（唯一入口）─┤ /rag/api/*  → HolaRAG :6300   │
YiBot :6500 ──┘   （auth 模式：验签→scope→注入身份头）└─► mcp-servers :6400（/retrieve）
                                                          │
                                              MySQL(权威) · Qdrant(向量) · ES(BM25) · RocketMQ(事件)
```

### 启动流程（速查）

| 依赖 | 地址 | 必需 | 说明 |
| --- | --- | --- | --- |
| MySQL 8.0 | `:3306` 库 `hola_rag` | ✅ | **权威源**（文档 / 分片 / 授权组 / 审计） |
| RocketMQ | `:8876`（Proxy，gRPC） | ✅ | 文档变更事件（**事务消息**；缺主题 → 消费者启动失败） |
| Qdrant | `:6333` | ✅ | 稠密向量（**可替换的索引缝**） |
| Elasticsearch | `:9200` | ✅ | 关键词召回（需 IK 分词插件，版本须与 ES 一致） |
| DubheHub 网关 | `:6080` | 生产必需 | `/rag/api/*` → 本引擎（注入身份头 + 共享凭证） |
| user-center | `:6200` | 生产必需 | 用户令牌签发（网关验签用其 JWKS） |

**全系统顺序（自底向上）**：MySQL / Redis → DubheHub 网关 + 控制面 → user-center →
**HolaRAG :6300** → mcp-servers :6400 → YiBot :6500 → Chatte :6173 / Station :6174。

```bash
# 构建
./mvnw -B clean package -DskipTests
# 启动（多实例：Nacos 注册 + ShedLock 互斥）
java -jar rag-web/target/rag-web-*.jar
# 验证
curl -s http://127.0.0.1:6300/actuator/health
```

> RocketMQ 主题须先在 broker 上建好（`hola_rag_doc_change` 必须是 **TRANSACTION** 类型，
> `hola_rag_chunk_index` 为普通主题）；ES 须带 IK 插件（见 §本地启动）。

### 对接方法（速查）

**唯一入口经网关**：`/rag/api/*` → 引擎 `/api/*`（R26）。前端与 mcp-servers **不再直连引擎**。

| 调用方 | 路径 | 鉴权 | 身份 |
| --- | --- | --- | --- |
| Chatte 前端 | `/rag/api/v1/admin/**` | `Authorization: Bearer {用户 access}` | 网关验签后注入 `X-User-Id` / `X-User-Scopes` |
| 网关 → mcp-servers → 引擎 | `POST /retrieve` | 共享凭证 + 透传身份头 | 同上 |

**身份头约定**（用户身份走请求头，**不作工具入参**）：

- `X-User-Id`——最终用户 id（缺失 → **401**，不降级为匿名可读）
- `X-User-Scopes`——用户 scope（`kb:{业务域}:read|write`、`rights:{uid}:*` 等）

**权限判定**：引擎按「网关注入的 scope ∩ 服务端从身份头推导的可见范围」共同判定——
scope 只**收窄**、绝不扩大（可见范围由 `acl_user_group` 的 `biz_domain` / `permission_tag` 推导）。

**管理面接口**（引擎基址 `/api/v1/admin`，经网关 `/rag/api/v1/admin/...`）：

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/api/v1/admin/acl-context` | 可见范围上下文（前端下拉**以引擎为准**） |
| GET | `/api/v1/admin/documents/page` | 分页列表（`bizDomain` / `status` / `keyword` / `page` / `size`） |
| GET | `/api/v1/admin/documents/{docId}` | 详情（元数据 + 生效分片数） |
| PUT | `/api/v1/admin/documents/{docId}` | 编辑元数据（标题 / 业务域 / 归属部门 / 权限标签 / 授权组） |
| DELETE | `/api/v1/admin/documents/{docId}` | 软删 |
| POST | `/api/v1/admin/documents/{docId}/restore` | 恢复（仅对已删除文档生效） |
| POST | `/api/v1/admin/documents/{docId}/reindex` | 重建索引（单文档粒度） |

**错误语义**：`401` 缺最终用户身份 ｜ `403` 越权（业务域不可见 / 缺 `kb:{域}:write`）｜
`404` 文档**不存在或不可见**（不可区分——403 等于确认存在）｜ `409` 状态冲突。

```bash
# 可见范围上下文（前端下拉数据源）
curl -s http://127.0.0.1:6080/rag/api/v1/admin/acl-context \
  -H "Authorization: Bearer $USER_ACCESS_TOKEN"
```

---

## 文档概述

### 1.1 目标

基于 **Spring AI Alibaba** 自研企业级 RAG 引擎，参考「权威源 + 向量索引分离」架构：MySQL 作为业务权威数据源，Qdrant 作为向量检索存储，MCP-Servers 作为上层工具调用薄包装层；实现文档解析、分块、向量化、混合检索、权限管控、增量同步、全量重建、MCP 工具对外服务的整套能力。

### 1.2 技术栈基线

| 组件 | 选型说明 |
|---|---|
| 核心框架 | Spring AI Alibaba（Embedding、Prompt、模型对接）；**文档解析层为 Apache Tika + jsoup**（`spring-ai-document-reader-*` 不存在，见 §2.1） |
| 业务数据库 | MySQL 8.0（文档元数据、Chunk 元数据、权限、治理状态、内容哈希） |
| 向量数据库 | Qdrant，通过自定义 `VectorIndex` 接口封装，便于未来替换为 Milvus 等 |
| 关键词索引 | Elasticsearch BM25（中文 IK 分词），通过 `KeywordIndex` 接口封装，定位为**可重建派生索引** |
| 消息队列 | RocketMQ，用于增量文档同步事件 |
| 对象存储 | MinIO（存储原始文档文件，MySQL 只维护对象 key 元数据） |
| API 通信 | Spring WebMvc（阻塞栈，§1.4 D5），HTTP 接口；MCP 协议对外提供 retrieve 工具 |
| 检索增强 | Qdrant 稠密向量检索 + Elasticsearch BM25 关键词检索 + 应用层 RRF 融合 + Cross-Encoder 重排 |
| 容错降级 | Resilience4j（熔断 / 超时 / 重试 / 舱壁），每类依赖独立实例 |
| 工具层 | mcp-servers，仅 MCP 协议适配，不包含任何 RAG 业务逻辑 |

### 1.3 约束与设计目标

1. **数据权威在 MySQL**：向量库仅保存检索所需的最小集合：`chunk_id`、向量、过滤标签；完整 chunk 内容、权限、状态全部落 MySQL。
2. **向量库可插拔**：全部向量操作封装 `VectorIndex` 抽象接口，业务代码不直接依赖 Qdrant SDK。
3. **最终一致性模型**：增量 MQ 消费 + 定时对账校验 + 全量重建三层兜底；向量库删除允许异步延迟，查询依靠 MySQL 回表做最终正确性校验。
4. **权限前置 + 回表双重校验**：Qdrant payload 携带业务域、权限标签做前置过滤；检索结果必须回表 MySQL 再次校验状态与权限，防止向量库脏数据泄露。
5. **分层部署**：RAG 核心应用独立部署；mcp-servers 为薄代理，仅做 MCP 协议与 RAG HTTP 接口的转换。
6. **关键词召回独立成层**：关键词检索封装为 `KeywordIndex` 抽象接口，与 `VectorIndex` 对称。V1.0 由 Elasticsearch BM25（中文 IK 分词）实现，**向量库不存正文、不承担关键词召回**；ES 为可重建派生索引，正文与权限权威源始终是 MySQL。
7. **权限语义可被索引层精确表达**：`permission_tag` 语义固定为「**任一命中即可见（OR）**」；需要 AND 组合的强约束通过**授权组（`acl_group`）**承载，Qdrant 侧用 `MatchAny` 表达组可见性。任何「Qdrant 过滤条件无法精确表达」的权限语义一律不得进入设计。
8. **chunk 生命周期必须闭环**：文档每次内容变更产生新 `version`，旧 version 的 chunk 必须在同一事务窗口内被显式失效（MySQL 置 `DELETED` + 向量库删除），不得出现「只增不减」的历史分片残留。
9. **跨系统一致性用事务消息，不自建消息队列**：MySQL 与 MQ 的双写一致性通过 RocketMQ 事务消息解决，`tx_log` 记录本地事务结论供回查。**不引入自研 Relay/轮询投递组件**，消息的可靠投递由 Broker 承担。
10. **鉴权沿用 Agent 网关既有链路**：不新建令牌体系、不自签 JWT。**最终用户身份只能来自网关注入的身份头**，绝不作为 MCP 工具入参或业务查询参数——入参可被调用方任意指定，等于自证身份，行级权限即刻失效。

### 1.4 本次评审收口的关键决策

> 下列五项在原方案中为开放选项或存在自相矛盾，现已定稿。**若要推翻，需同步回改本文所有相关章节。**

| # | 决策点 | 定稿结论 | 关联章节 |
|---|---|---|---|
| D1 | BM25 关键词召回落在哪里 | **Elasticsearch BM25 实现**，走 `KeywordIndex` 抽象。理由：① MySQL InnoDB FTS 的相关性排序是 TF-IDF 变体而非真 BM25，且中文按 ngram 单字/双字切分，召回质量明显不足；② MySQL 全文索引与 ES 并存会造成「MySQL 能查到、ES 查不到」的分叉行为；③ ES 支持可插拔中文分词器（IK），中文 BM25 质量可用。代价：多一个外部组件与一份正文副本——但 ES 明确定位为**可重建派生索引**，MySQL 仍是唯一权威源。**已移除 MySQL FULLTEXT 索引**（迁移 `V5__drop_mysql_fts.sql`），正文只保留一份副本 | §2.3.3、§2.4、§4 |
| D2 | 权限标签 AND / OR 语义 | `permission_tag` = **OR**（任一命中即可见）；强约束走 **`acl_group` 授权组**（组内是 AND 关系，组间是 OR）。Qdrant payload 同时携带 `acl_group` 与 `permission_tag`，均用 `MatchAny` | §2.4、§2.8、§7.1 |
| D3 | Embedding 服务形态 | **私有化部署优先**（企业文档不出内网），默认 bge-m3 / 1024 维，同时提供稠密与稀疏输出。若走公有云 API（通义等）必须在 §7.1 完成数据出域合规评估后再启用 | §2.3.1、§7.1 |
| D4 | Cross-Encoder 重排部署形态 | **独立 rerank 服务**，进程外调用，HTTP + 独立熔断实例；默认关闭，由配置中心开关控制。严禁放在 `retrieveExecutor` 进程内以免抢占在线检索线程 | §2.4、§7.2 |
| D5 | Web 技术栈 | **Spring MVC（阻塞栈）+ 专用 `retrieveExecutor`**，不使用 WebFlux。理由：MySQL JDBC、Qdrant gRPC、Embedding HTTP、rerank HTTP 均为阻塞调用，WebFlux 下必须额外切弹性调度器，收益低于复杂度 | §7.2 |
| D6 | MySQL→MQ 双写一致性 | **RocketMQ 事务消息**（半消息 + 本地事务 + 事务回查），配套 `tx_log` 事务状态表。理由：投递可靠性由 Broker 承担，业务侧只保证「本地事务结论可回查」，无需自建 Relay 轮询组件；代价是回查必须查主库、事务消息不支持延时消息 | §2.5.1、§7.2 |
| D7 | 鉴权与令牌传递 | **沿用 DubheHub Agent 网关既有链路，不自建鉴权体系**：网关 HS256 验签（agent-token + 可选 OBO 用户 token）→ Scope 判定 → 注入 `X-MCP-Token`（来源校验）与 `X-User-Id`/`X-User-Scopes`（用户身份）→ mcp-servers 透传 → RAG 应用解析。**用户身份走请求头，不作工具入参** | §2.4、§2.6、§7.1.1 |


---

## 工程形态（HolaRAG 应用）

> 本节说明代码工程本身，与上文的架构设计配套。变更记录见 OpenSpec `adopt-es-bm25-and-springboot-runtime`。

### 模块划分

| 模块 | 职责 | 关键依赖 |
|---|---|---|
| `common` | 公共 DTO、异常、工具 | — |
| `rag-core` | 解析、切分、向量化与检索（向量 + ES BM25 双路召回、RRF、索引重建、对账） | `elasticsearch-java`、`elasticsearch-rest-client`、JDBC |
| `rag-mq` | RocketMQ 事务消息生产与拉模式消费（回查、幂等、版本过期判定） | `rocketmq-client-java` 5.2.2（gRPC） |
| `rag-web` | HTTP 接口、配置、探针、调度（多实例部署入口） | `spring-boot-starter-web`、`actuator`、Flyway、Nacos、ShedLock |

模块依赖单向：`common ← rag-core ← rag-web`，`common ← rag-mq ← rag-web`，无循环依赖。

### 依赖基线

| 依赖 | 版本 | 说明 |
|---|---|---|
| Java | 17 | — |
| Spring Boot | 3.3.4 | 与 mcp-servers 对齐 |
| RocketMQ 客户端 | `rocketmq-client-java` 5.2.2 | gRPC 客户端，走 RocketMQ **Proxy** 端点 |
| Elasticsearch 客户端 | `elasticsearch-java` 8.15.3 | 与 ES 服务端版本严格一致 |
| Apache Tika | `tika-core` + `tika-parsers-standard-package` 2.9.3 | 统一多格式解析（PDF/Word/Excel/HTML/Markdown/纯文本） |
| jsoup | 1.18.1 | 网页正文提取（与 mcp-servers 同款） |
| Apache HttpClient | `httpclient` 4.5.14 | 网页抓取传输层：自定义 DNS 解析，把连接固定到已校验 IP |
| Jackson | 由 Spring Boot 管理（2.17.x） | 权限标签 / 授权组落库为 JSON 数组 |
| MinIO 客户端 | `minio` 8.5.12 | 原始文件对象存储（多实例共享；MySQL 只存 `object_key`） |
| Resilience4j | `resilience4j-spring-boot3` 2.1.0 | 熔断 / 重试 / 舱壁（每类依赖独立实例）；超时用传输层实现（见 §7.2） |
| Flyway | 由 Spring Boot 管理 | 迁移脚本位于 `rag-web/src/main/resources/db/migration/` |

> **版本一致性是硬约束**：ES 客户端与服务端大版本必须一致；IK 插件版本也必须与 ES 严格一致，否则 ES 拒绝加载插件。

### 表结构管理

迁移脚本位于 **`rag-web/src/main/resources/db/migration/`**（即应用自身的 classpath），由应用启动时的 Flyway 统一执行：

| 脚本 | 内容 |
|---|---|
| `V1__core_schema.sql` | `doc_info`、`doc_chunk` |
| `V2__auth_audit.sql` | `acl_group`、`acl_user_group`、`audit_query_log` |
| `V3__tx_message.sql` | `tx_log`、`mq_idempotent`、`index_version` |
| `V4__ops_governance.sql` | `reconcile_report`、`rebuild_task`、`ingest_task`、`dlq_review` |
| `V5__drop_mysql_fts.sql` | 移除 `doc_chunk` 的 MySQL FULLTEXT 索引（关键词召回改由 ES BM25 承担） |
| `V6__acl_group_scope_columns.sql` | `acl_group` 补 `biz_domain` / `permission_tag`（可见范围的数据来源） |
| `V7__document_title.sql` | `doc_info` 补 `title`（管理面展示与标题检索用） |
| `V5__drop_mysql_fts.sql` | 移除 MySQL FULLTEXT 索引（关键词召回改由 ES 承担） |
| `V6__acl_group_scope_columns.sql` | 为 `acl_group` 增加 `biz_domain` 与 `permission_tag`（授权组的作用域，使可见范围可由数据推导） |

**`baseline-on-migrate` 关闭**：baseline 会让既有版本的迁移被静默跳过，schema 脱离版本管理。空库由 Flyway 正常执行全部迁移；非空库若无历史记录将直接失败——暴露问题而非掩盖。

### 本地启动

```bash
# 1. 依赖服务
#    MySQL     :3306  库 hola_rag（账号见 application.yml，默认 hola/hola）
#    RocketMQ  :8876  Proxy 端点（gRPC，非 HTTP）
#    Qdrant    :6333  稠密向量
#    ES        :9200  关键词召回（需 IK 插件，见下）
#
# 1.1 RocketMQ 主题（broker 上需存在，缺主题会导致消费者启动失败）：
#    hola_rag_doc_change   文档变更事件——**必须是 TRANSACTION 类型**：
#                           应用用 RocketMQ 事务消息投递，普通主题会被 broker 拒收
#                           （actualMessageType=TRANSACTION, acceptMessageTypes=[NORMAL]），
#                           表现为上传接口返回 400，而根因在消息投递侧
#    hola_rag_chunk_index  分片索引事件（普通消息）
#    docker exec rmqbroker sh mqadmin updateTopic -n rmqnamesrv:9876 \
#      -c DefaultCluster -t hola_rag_doc_change -a +message.type=TRANSACTION
#    docker exec rmqbroker sh mqadmin updateTopic -n rmqnamesrv:9876 \
#      -c DefaultCluster -t hola_rag_chunk_index
#
# 1.2 broker 对外通告地址（brokerIP1）必须可达：
#     broker 与 proxy 同容器时用 127.0.0.1 即可（宿主机上的应用经已映射端口访问）；
#     写成宿主机 LAN IP 时，**容器内连不通**（docker 端口映射不支持 hairpin），
#     表现为消费者启动失败 "Expected the service SimpleConsumerImpl-1 [FAILED]"。
#     配置在挂载的 broker.conf 里，改完需重启 broker 生效。
#
# 1.3 brokerIP1 一律写 127.0.0.1（**不写宿主 LAN IP**）：
#     宿主网卡 IP 会变（本机已从 192.168.1.75 变成 192.168.1.78），
#     写死 LAN IP 会在换网络/换网段后静默失效；回环地址不受影响。
#     代价：**容器内的 mqadmin 要用 broker 容器里的 127.0.0.1** 去连 broker，
#     所以建主题的命令要在 broker 容器内执行（见 1.1）。
#
# 1.4 RocketMQ 5.x 的 **proxy 必须独立进程**（mqproxy），broker 的 enableProxy 不会拉起它：
#     引擎用的是 rocketmq-client-java（gRPC 客户端），只认 proxy 端点
#     （rocketmq.proxy-endpoint=127.0.0.1:8876），没有 proxy 就连不上。
#     同容器双进程的命令形如：
#       sh -c 'cd $ROCKETMQ_HOME/bin && ./mqbroker -n rmqnamesrv:9876 -c /home/rocketmq/conf/broker.conf \
#              & (等 broker 在 namesrv 注册完成) && ./mqproxy -n rmqnamesrv:9876 & wait'
#     两个细节：① 代理必须在 **broker 注册完成之后**再起，否则
#        "create system broadcast topic DefaultHeartBeatSyncerTopic failed"；
#        ② broker 真正读的配置路径是 /home/rocketmq/conf/broker.conf
#        （不是版本号目录那份），配置要挂到这个路径并用 -c 显式指定；
#        ③ 存储卷属主要与容器用户一致（uid 3000），否则 broker 启动即失败。
#
# 1.5 对象存储 MinIO（原始文件落桶，MySQL 只存对象 key）：
#     docker run -d --name hola-minio -p 9000:9001 -p 9001:9001 \
#       -v hola-minio-data:/data \
#       -e MINIO_ROOT_USER=minioadmin -e MINIO_ROOT_PASSWORD=minioadmin \
#       minio/minio:RELEASE.2025-04-22T22-12-26Z
#     引擎侧：OBJECT_STORE_TYPE=minio（默认）/ MINIO_ENDPOINT=http://127.0.0.1:9000
#             MINIO_ACCESS_KEY=minioadmin / MINIO_SECRET_KEY=minioadmin
#             MINIO_BUCKET=hola-rag（不存在时引擎启动自动建桶）
#     控制台 http://127.0.0.1:9001；
#     多实例部署必须用它——本地目录（object-store.type=local）多实例之间读不到彼此写的文件。

# 2. 构建并测试
mvn clean test          # 单测不依赖外部服务；ES 集成测试在 ES 不可用时自动跳过
mvn install -DskipTests

# 3. 启动
#    本地若 Nacos 容器未映射 gRPC 端口（9848/9849），需关掉注册与配置拉取，
#    否则启动会在 Nacos 连接上失败：
mvn -pl rag-web spring-boot:run -Dspring-boot.run.profiles=dev \
  -Dspring-boot.run.arguments="--spring.cloud.nacos.discovery.enabled=false \
                                --spring.cloud.nacos.config.enabled=false"

# 4. 验证
curl http://127.0.0.1:6300/actuator/health
```

> **本地最小验证**（需要一个可见范围内的授权绑定，见 §7.1 的 `acl_user_group`）：
>
> ```bash
> H=(-H "X-MCP-Token: $MCP_GATEWAY_TOKEN" -H "X-User-Id: user-1" -H "X-User-Scopes: kb:hr:read")
> curl "${H[@]}" "http://127.0.0.1:6300/api/v1/admin/documents/page"
> curl -X POST "${H[@]}" -H 'Content-Type: application/json' \
>   -d '{"title":"会议纪要","content":"# 纪要\n正文","bizDomain":"hr"}' \
>   "http://127.0.0.1:6300/api/v1/documents/text"
> ```
>
> 入库是异步的：返回 202 后经 RocketMQ 事务消息 → 消费端解析切分 → 落库，
> 文档状态由 `PENDING` 变为 `ACTIVE`（实测约 5 秒）。

### Elasticsearch（含 IK 中文分词）

IK 是第三方插件，官方镜像不带，需自建镜像。**插件版本必须与 ES 严格一致**：

```bash
# 1. 取插件（版本号须与 ES 一致）
curl -sSL -o ik.zip https://get.infini.cloud/elasticsearch/analysis-ik/8.15.3

# 2. 自建镜像
cat > Dockerfile <<'EOF'
FROM docker.m.daocloud.io/library/elasticsearch:8.15.3
USER root
ADD ik.zip /tmp/ik.zip
RUN mkdir -p /usr/share/elasticsearch/plugins/analysis-ik  && (unzip -q /tmp/ik.zip -d /usr/share/elasticsearch/plugins/analysis-ik      || (cd /usr/share/elasticsearch/plugins/analysis-ik && jar xf /tmp/ik.zip))  && chown -R elasticsearch:root /usr/share/elasticsearch/plugins/analysis-ik  && rm -f /tmp/ik.zip
USER elasticsearch
ENV ES_JAVA_OPTS="-Xms512m -Xmx512m"
EOF
docker build -t hola-rag/elasticsearch-ik:8.15.3 .

# 3. 启动（单节点，堆按磁盘余量调整）
docker run -d --name hola-es -p 9200:9200 -p 9300:9300 \
  -e "discovery.type=single-node" -e "ES_JAVA_OPTS=-Xms512m -Xmx512m" \
  -e "xpack.security.enabled=false" \
  hola-rag/elasticsearch-ik:8.15.3

# 4. 验证分词（应切出多字词而非单字）
curl -s -X POST http://127.0.0.1:9200/_analyze -H 'Content-Type: application/json' \
  -d '{"analyzer":"ik_max_word","text":"本文档介绍向量检索的基本原理与混合召回策略"}'
```

> **IK 缺失时不会启动失败**：应用探测不到 `ik_max_word` 会自动降级为内置 `standard` 分词器并告警（`degraded=true`），中文按单字切分，召回质量下降但链路可用。

### 探针

| 端点 | 含义 |
|---|---|
| `/actuator/health/liveness` | 仅进程状态；依赖抖动时**仍为存活**，避免 Pod 反复重启 |
| `/actuator/health/readiness` | MySQL / ES / RocketMQ / Qdrant 连通性；不可用则不接流量 |

多实例部署的完整约束见 §7.7。

## 一、系统整体组成

### 1. Spring Boot RAG 核心应用（独立部署）

> 整个 RAG 业务逻辑全部在此服务，对内提供 HTTP 检索接口，**不直接暴露 MCP 协议给客户端**。

职责：

1. 文档解析、多格式加载、网页抓取、内容清洗；
2. 文档分块：可插拔 Chunker 策略，按文档类型路由分块逻辑；
3. Spring AI Alibaba `EmbeddingModel` 调用，模型版本管理；
4. 向量索引抽象层实现（Qdrant 适配器）与关键词索引抽象层实现（Elasticsearch BM25 适配器）；
5. 双路召回、RRF 融合、Cross-Encoder 重排的检索编排；
6. MySQL 元数据 CRUD、**鉴权与权限上下文解析**、权限校验、状态治理；
7. MQ 事件消费，增量索引更新；
8. RocketMQ 事务消息发送与回查（`tx_log` 事务状态表）、PENDING 补偿扫描；
9. 定时对账任务、全量重建任务；
10. 对外 HTTP 接口：`POST /retrieve` 检索接口、文档写入接口、管理接口。

### 2. mcp-servers 轻量包装层（独立服务）

> **无任何 RAG 业务逻辑，纯协议适配层。**

- 对外暴露 MCP 协议工具 `retrieve(query, top_k, biz_domain?)`；
- 内部是 HTTP 客户端（WebClient）调用 RAG 核心应用的 `POST /retrieve` 接口；
- 将 RAG 返回结果转换为 MCP 工具返回格式，保留来源引用信息（doc_id、uri、章节路径）；
- 处理超时、降级；RAG 核心服务故障时返回明确错误，禁止自行编造检索答案。
- **透传身份而非权限**：mcp-servers 将调用方凭证（API Key / OAuth token）透传给 RAG 核心应用，由**服务端**解析权限上下文。mcp-servers 自身不解析、不缓存、不裁剪权限，也**不透传任何客户端提供的 permission_tag**（§7.1）。
- **一个 MCP 实例对应一组租户**，禁止跨租户共享实例。

### 3. MySQL（权威数据源）

存储：

1. **文档主表 doc_info**：`doc_id`、原始文件对象 key、文档类型 `doc_type`、业务域 `biz_domain`、权限标签 `permission_tag`、状态 `status`（PENDING / ACTIVE / DELETED）、文档指纹 `content_hash`、版本 `version`；
2. **chunk 分片表 doc_chunk**：`chunk_id` 主键、`doc_id` 外键、chunk 内容文本、`doc_type`、`heading_path` 章节路径、`chunk_strategy` 分块策略、`tenant_id`、`biz_domain`、`permission_tag`、`acl_group`、`content_hash` 分片指纹、`vector_indexed` 是否完成向量入库、`status` 分片生命周期、`version` 版本号、`index_version` 索引版本。

> 所有权限、删除状态、治理状态以 MySQL 为准；向量库仅用于加速召回。
>
> 完整字段约束见 §2.8，全量配套表见 §2.9。

### 4. Qdrant（VectorIndex 实现）

> 只存检索最小数据集：`chunk_id`、向量 vector、payload 过滤标签集合（`biz_domain`、`permission_tag`），**不存储完整 chunk 文本内容**。

- 利用 Qdrant payload filter 做前置业务域、权限过滤；
- **仅承担稠密向量检索**；关键词召回由 Elasticsearch BM25 承担（见 §1.4 D1）。因此 Qdrant 侧不启用稀疏向量、不启用原生 hybrid/RRF，RRF 统一在应用层做（见 §2.4）；
- 实现自定义 `VectorIndex` 接口：批量 upsert、批量 delete（按 filter）、稠密 query、scroll 枚举、collection 别名管理（见 §2.3.2）；
- collection 支持别名机制，用于全量重建时原子切换索引。

### 5. MQ 增量同步通道

- 文档新增 / 更新 / 删除写入 MySQL 后，发送 MQ 事件；事件携带 `doc_id`、`version`、`operation`（UPSERT / DELETE）；
- RAG 核心应用消费 MQ 事件驱动解析、分块、向量化、向量库更新；
- 事件携带版本号，消费者实现 last-write-wins 幂等处理。
- **投递方式为 RocketMQ 事务消息**（§2.5.1）：半消息 + 本地事务 + 事务回查三段式，保证 MySQL 写与消息投递的最终一致；回查结论取自持久化的 `tx_log` 事务状态表。
- 事务消息的 Producer Group 独立配置（`rag-tx-producer-group`），不与其他类型消息共用。

### 6. 对象存储 MinIO（可选）

存储 PDF、Word 等原始文件；MySQL 只保存对象存储 key，不保存原始大文件。

### 7. 系统分层架构
![img.png](img.png)

---

## 二、核心功能详细设计

### 2.1 文档写入、解析与清洗

**实现**：Apache Tika 2.9.3 统一多格式解析 + jsoup 1.18.1 网页正文提取，抽象层为 `DocumentParser` + `DocumentParserRegistry`（可插拔，解析器不感知来源差异）。

> **原方案表述已修正**：`spring-ai-document-reader-*` 系列在 Maven 中央仓库**不存在**（metadata 为空，1.1.0-M3 返回 404），「基于 Spring AI Alibaba DocumentLoader 做扩展」无法照搬，解析层改用 Tika（覆盖 PDF/Word/Excel/HTML/Markdown/纯文本）+ jsoup（网页路径）。抽象层保持可插拔形态，后续接入其它解析实现无需改调用方。

1. 支持输入源：本地文件上传、MinIO 文件引用、网页 URL 链接（统一为 `DocumentSource`）；
   - **三条写入口共用一道写入闸门**（`DocumentIngestWriter`）：可见范围判定 → 租户写入配额 →
     落对象存储 → `doc_info` 与 `tx_log` 同事务 → RocketMQ 事务消息。
     鉴权口径、配额口径与事务语义不分叉（§2.10）；
   - 写入口清单：`POST /api/v1/documents`（文件上传）、`POST /api/v1/documents/crawl`（网页抓取）、
     `POST /api/v1/documents/text`（粘贴文本）；
2. 解析能力：PDF、Word、Excel、CSV、Markdown、纯文本、HTML；网页 URL：抓取 → 正文提取（剔除导航栏、广告、页脚）→ 输出 Markdown 形态正文；
   - **PDF 无文本层（扫描件）当前按失败处理**：标记 `PARSE_FAILED`、原因「无文本层，待 OCR」。OCR 引擎接入属后续变更（§7.5），接入后该状态被直接消费，解析逻辑无需改动；
3. 内容清洗：空白字符标准化，去除页眉页脚，特殊非法字符过滤；
4. 指纹去重：文档级 `content_hash`；chunk 级 `content_hash`，避免重复入库；
5. 写入流程：文档解析完成后，通过 RocketMQ 事务消息发送半消息，在**同一 MySQL 事务**内写入文档主表 `status=PENDING`、`version+1` 与 `tx_log`（COMMITTED）；通知 Broker 提交后由消费者异步处理（§2.5.1）。

**解析失败语义（权威状态，落在 `doc_info`）**：

| 失败原因 | 状态 | 处理 |
|---|---|---|
| 类型不支持 / 魔数与声明不符 | `PARSE_FAILED` | **不按纯文本兜底**——兜底会让二进制文件产生乱码分片污染索引 |
| 正文为空（扫描件无文本层） | `PARSE_FAILED` | 原因标注「待 OCR」，属可运营状态（人工队列），不是静默失败 |
| 超出解析上限（页数 / 单元格数 / 正文字节） | `PARSE_FAILED` | 超限即失败，**不截断后继续入库** |
| 解析过程异常 | `PARSE_FAILED` | 记录根因而非最外层包装信息 |

- 解析失败**不写任何分片**：`doc_chunk` 中该文档无任何记录，索引中不产生空内容；
- **可重试**：失败次数记在 `ingest_task.retry_count`，原始异常记在 `ingest_task.last_error`；
- **解析流式化**：输入流不整文件读入内存（内存占用只与正文累积量相关），单文档设页数 / 单元格数 / 正文字节上限，超限在解析过程中即被拦截；
- **线程隔离**：解析任务在 `ingestExecutor` 独立线程池执行，与 `retrieveExecutor` 物理隔离（§7.2 第 3 项），大文件解析不会劣化 `/retrieve` 的 P99。

> `chunk_id` 的派生规则见 §2.3.2（内容寻址）；chunk 元数据必须包含 `tenant_id` 与 `acl_group`，缺任一项则拒绝入库——否则该分片无法参与权限过滤，只能作为不可检索数据存在。

### 2.2 可插拔分块 Chunker 框架

统一接口 `Chunker` + 策略注册层 `ChunkerRegistry`。实现方只需关心「正文 → 分片」，权限与租户上下文由 `ChunkerContext` 统一注入——避免各策略各自拼装权限字段导致遗漏（缺 `tenant_id` / `acl_group` 的分片无法参与权限过滤）。

```java
public interface Chunker {
    List<Chunk> split(ParsedDocument document, ChunkerContext context);
    String getSupportDocType();   // "*" 表示通用兜底策略
    String getStrategyName();     // 落库到 doc_chunk.chunk_strategy
}
```

- 策略注册层 `ChunkerRegistry`：按 `doc_type` 路由；**未匹配时使用兜底策略，不中断处理**——任何未被专用策略覆盖的类型（含格式误判）都应能被切分，否则入库链路会在此断掉。

**V1.0 内置两种策略**：

| 策略 | 适用 | 关键点 | 状态 |
|---|---|---|---|
| `markdown-structure` | Markdown | 识别标题层级并注入父级 `heading_path`（标题栈维护层级；跳级补空层级不报错） | ✅ 已实现 |
| `recursive-character` | 通用叙事文本（兜底） | 最大长度 + 重叠切分；尾片过短且能放下则并入前一片 | ✅ 已实现 |

**后续策略排期**：条款分块、FAQ 分块、表格专项分块排在 **V1.1**（§5）；代码文档 AST 分块未排期。届时只需新增 `Chunker` 实现并注册，**不改动本框架的抽象**。

每个 Chunk 输出携带元数据：`chunk_strategy`、`doc_type`、`heading_path`、`tenant_id`、`biz_domain`、`permission_tag`、`acl_group`、`content_hash`（`chunk_id` 与 `occurrence_no` 由框架按 §2.3.2 规则派生），全部存入 MySQL chunk 表。

### 2.3 向量化与 VectorIndex 抽象层

#### 2.3.1 Embedding 模型管理

**实现**：对接**百炼（DashScope）**，形态与 mcp-servers 一致——`text-embedding-v3`、1024 维、
`compatible-mode/v1` 兼容模式、`Authorization: Bearer {api-key}` 鉴权。

> **为何不引 langchain4j**：mcp-servers 用 `langchain4j-dashscope` 的 `QwenEmbeddingModel`，
> 它会传递引入**阿里 DashScope SDK**（整套 SDK 只为一次 HTTP 调用）。
> 百炼的 `compatible-mode` 本身就是 **OpenAI 兼容协议**（请求体 `{model,input,dimensions}`、
> 响应 `{data:[{embedding:[...]}]}`、Bearer 鉴权），因此直接按兼容协议调用即可，
> **零新增依赖**，且与 mcp-servers 用同一套参数名（`dashscope.api-key` /
> `dashscope.embedding-model` / `dashscope.base-url`），运维不必记两遍。

##### 多通道容灾（VectorChannel）

向量通路不是「一个模型 + 一个 collection」，而是**一条通道链**：每个通道 = 一个 Embedding 模型
+ **与其向量空间严格匹配**的一个 Qdrant collection。通道按配置顺序组成容灾链，
前一通道不可用（超时 / 熔断 / 服务不可用 / 无凭证）时自动切到下一通道。

> **为什么必须一模型一 collection**：不同模型的向量空间不可比，**即使维度相同也不能混用**
> ——百炼 `text-embedding-v3` 与本地 `qwen3-embedding:0.6b` 都是 1024 维，
> 但用 A 模型的向量查 B 模型的 collection **不会报错**，只会让召回静默变差
> （表现为「搜得到但完全不相关」），比直接失败更难排查。
> 通道把「模型 ↔ 向量空间 ↔ collection」绑在一个对象上，这个错误在类型层面就不可表达。

- **配置**（`application.yml`，`embedding.channels[]` 顺序即优先级）：

  | 配置项 | 默认值 | 说明 |
  |---|---|---|
  | `embedding.channels[].id` | — | 通道标识（出现在日志、指标、审计与响应 `vector_source` 中） |
  | `embedding.channels[].base-url` | — | Embedding 服务基地址（**OpenAI 兼容协议**） |
  | `embedding.channels[].api-key` | 空 | 凭证；仓库里不落明文 |
  | `embedding.channels[].require-api-key` | `true` | 为 false 时允许空凭证且不发 `Authorization` 头（本地 Ollama 用） |
  | `embedding.channels[].model` | — | 模型标识 |
  | `embedding.channels[].dimension` | — | 向量维度（须与本通道 collection 一致） |
  | `embedding.channels[].collection` | — | 本通道向量所在的 collection（**通道之间不得共用**） |
  | `embedding.channels[].timeout-millis` | `150` | 单次调用超时（本地推理要放宽到数千毫秒） |
  | `embedding.channels[].enabled` | `true` | 关停通道 |
  | `embedding.backfill-interval-ms` | `600000` | 备用索引的定时回填间隔 |

  > **兼容**：`dashscope.*` 保留为**兼容垫片**——未配置 `embedding.channels` 时按旧配置
  > （`dashscope.*` + `qdrant.*`）合成单个主通道，行为与改造前完全一致，既有部署零改动。
  > `DASHSCOPE_*` 环境变量名保持不变，部署脚本不需要跟着改。

- **内置通道**：`dashscope`（百炼，公有云）+ `ollama`（本地 `qwen3-embedding:0.6b`，OpenAI 兼容
  端点 `/v1/embeddings`）。⚠️ Ollama 的**原生端点 `/api/embeddings` 返回空向量数组**——
  不报错、只是没数据，用它做备用通道的表现会是「向量通路永远返回空」；
- **无 api-key 就不发请求**：要求鉴权的通道未配置凭证时调用直接失败 → 切下一通道；
  不发「无鉴权请求」既避免被服务端拒绝，也避免把查询词发到不该去的地方；
- **每通道独立容错实例**：熔断/重试/超时按通道独立配置
  （`embedding` / `embeddingOllama` / `qdrant` / `qdrantOllama`）——
  本地推理比云 API 慢一个量级（首调约 2s、热调约 60ms），不能沿用云通道的 150ms 超时；
- **数据出域**：百炼为公有云 API，**启用前须完成 §7.1 的数据出域合规评估**，
  或改用私有化部署并把 `base-url` 指向内网网关；
- **启动期核对空间**：按通道核对 Qdrant collection 的**实际维度**，
  不一致则主通道 fail fast（换模型即换维度，必须换 collection 并触发全量重建），
  备用通道禁用并告警（备用不可用不该拖垮启动）；
- **入库侧双写**：分片向量按通道分别计算、分别写入各自 collection；
  **全部通道失败**才向上传播（消息不确认 → 重投），单通道失败不阻塞入库，
  缺口由回填任务补齐——否则一个长期不可用的备用通道会把入库链路永久堵死；
- **故障转移即降级**：切到备用通道时响应 `degraded=true` 且 `vector_source` 给出实际通道，
  审计同步落库——「主通道长期挂着、一直用备胎」必须能被按通道聚合发现；
- **失败即降级**：所有通道都不可用时抛异常 → 检索降级为关键词通路，**绝不编造向量**。

##### 启用备用通道的操作清单

⚠️ **空备份索引上的故障转移比没有容灾更危险**——切过去返回 0 条，
用户以为「没查到」，实则「没数据」。因此启用备用通道是三步，缺一不可：

1. **配置**：`embedding.channels[]` 配好备用通道（模型 / 维度 / **独立 collection**）；
2. **启动**：应用自动创建该通道的 collection（日志：`向量通道就绪 count=N ids=[...]`）；
3. **回填**：定时任务按缺口把权威源的分片补进备用 collection
   （`chunk_vector_state` 记录每个「分片 × 通道」的写入状态，即缺口表）；
4. **核对覆盖率**：`SELECT channel_id, COUNT(1) FROM chunk_vector_state GROUP BY channel_id;`
   备用通道的覆盖应与主通道同量级；
5. **演练**：停掉主通道（或把它的 api-key 置空）→ 检索应返回 `vector_source=备用通道`
   且 `degraded=true` → 恢复主通道。

#### 2.3.2 VectorIndex 抽象接口

```java
public interface VectorIndex {
    /** 批量写入/覆盖，point id 由 chunkId 派生 */
    void upsertBatch(List<IndexPoint> points);

    /** 按 filter 批量删除（doc_id / version 维度），用于文档失效与删除 */
    int deleteByFilter(Map<String, Object> filter);

    /** 稠密向量召回，filter 为前置过滤条件 */
    List<IndexRecord> query(float[] vector, int topK, Map<String, Object> filter);

    /** 游标枚举全量 point，用于定时对账任务比对 chunk_id 集合 */
    List<String> scrollIds(String cursor);

    /** 全量重建：新建 collection / 别名原子切换 / 清理旧 collection */
    void createCollection(String name, int dimension);
    void switchAlias(String alias, String targetCollection);
    void dropCollection(String name);
}
```

- `QdrantVectorIndex` 实现该接口；业务代码不直接依赖 Qdrant SDK；后续切换 Milvus 仅新增实现类；
- `filterTags` 包含 `biz_domain`、`permission_tag`、`acl_group`、`doc_id`、`version`，同步存入 Qdrant payload 用于前置过滤；
- **point id 规则**：`chunkId` 为业务 UUID 字符串，Qdrant point id 必须为 UUID 或无符号整数。约定 `chunk_id` 由 `UUIDv5(namespace, doc_id + ":" + content_hash)` 生成——**内容寻址**使得同一分片重复入库天然幂等，且可安全重放；
- **`acl_group` 是 payload 的必备过滤字段**：Qdrant filter 支持 `MatchAny`（数组任一命中），可精确表达「组间 OR」；AND 语义在组内收敛，不依赖索引层做集合包含判断。

#### 2.3.3 KeywordIndex 抽象接口（关键词召回）

```java
public interface KeywordIndex {
    /** BM25 关键词召回，filter 与向量通路保持同构 */
    List<KeywordHit> search(String query, int topK, Map<String, Object> filter);
}
```

- V1.0 实现：`EsKeywordIndex`——**Elasticsearch BM25**，中文用 IK 分词器（建索引 `ik_max_word` / 查询 `ik_smart`）；
- **ES 是派生索引**：分片正文、权限、状态一律以 MySQL 为准，ES 可随时从权威源全量重建（`EsIndexManager#rebuildFromAuthoritativeSource`）；
- **过滤字段必须为 `keyword` 类型**（`tenant_id` / `biz_domain` / `permission_tag` / `acl_group`），用 `text` 会走分词匹配，「任一命中」语义失效；
  - **既有索引必须校验 mapping**：老索引 / 手工建的索引可能把这些字段建成 `text`，
    过滤条件打在分词字段上**一条都命中不了**——表现为「上传成功、索引里有分片、接口 200、
    模式显示 `KEYWORD_ONLY`」，却没有一条告警指向真正的原因；
    `EsIndexManager.ensureIndexWithMappingCheck()` 做**只读**校验（不符即判不符），
    `KeywordIndexSelfHeal` 在启动时据此**重建索引并从权威源回填**（ES 是派生数据，权威源在 MySQL）；
- **数组过滤用 `terms` 查询**（ES 数组语义天然是「任一命中」，与 Qdrant `MatchAny` 对齐），**不得使用会产生 AND 语义的查询**；
- **分词器降级**：IK 是第三方插件，部署环境未必安装。探测不到时降级为内置 `standard`（中文按单字切分，召回质量下降但链路可用），并置 `degraded=true` 告警。探测方式是「建临时索引指定该分词器」——比解析插件列表更可靠；
- **单字中文查询**：IK 对单字匹配不稳定，服务层显式识别单字 query 并**降级为纯向量通路**（`degraded=true, mode=vector_only`），不得返回空集；
- MySQL 的 FULLTEXT 索引已由迁移 `V5__drop_mysql_fts.sql` 移除，避免双份正文与写放大。

### 2.4 检索链路设计

> 接口：`POST /retrieve`，RAG 核心应用内部接口，供 mcp-servers 调用。

1. 用户 query 入参，**先做鉴权与权限上下文计算**（见 §7.1、§7.1.1）：由 `GatewayIdentityResolver` 从网关注入的身份头（`X-User-Id` / `X-User-Scopes`）解析出 `user_id`，结合 `acl_user_group` 查得可见 `tenant_id`、`biz_domain`、`permission_tag`、`acl_group` 集合。**接口不接收客户端传入的权限标签，也不接受用户身份作为业务入参**；
2. **双路召回**：
   - 通路 1（稠密）：`VectorIndex#query` Qdrant ANN 检索，传入 `biz_domain` / `permission_tag` / `acl_group` 前置过滤，返回候选 `chunk_id` 集合，取 `topK*2` 扩大候选池；
   - 通路 2（关键词）：`KeywordIndex#search` Elasticsearch BM25 召回，**施加与通路 1 同构的过滤条件**（租户 + 可见标签 + 可见组，ES 侧用 `terms` 表达任一命中），返回候选 `chunk_id` 集合，取 `topK*2`；
   - 两路**并行执行**，任一路降级不阻塞另一路；
3. **RRF 融合排序**（应用层）：两路结果按 `score = Σ 1/(k + rank_i)` 融合，`k` 取 60（标准取值，Qdrant 默认的 `k=2` 不是 RRF 标准值，不可直接沿用）；
4. **MySQL 回表校验（不可跳过）**：批量 `WHERE chunk_id IN (...)` 查询 chunk 表，校验：
   - chunk 所属文档状态为 ACTIVE，非 DELETED；
   - chunk 自身 `status` 为 ACTIVE（非历史版本残留分片，见 §2.5.1）；
   - 再次校验 `permission_tag` 权限与 `acl_group` 可见性；
   - 过滤软删除、未生效分片；
5. 可选：**Cross-Encoder 重排**（默认关闭，配置中心开关控制，见 §1.4 D4），对融合候选集做精排；
6. 组装返回结果：chunk 文本内容、doc_id、来源 URI、`heading_path`、分数，返回给 mcp-servers。

> 设计要点：Qdrant 前置过滤用于减少候选数量，MySQL 回表作为最终真相源。**两路召回的过滤条件必须同构**——任一路漏掉权限过滤，都会让无权内容进入候选池并挤占 top_k 名额（表现为「搜不到」而非「报错」，极难排查）。

**实现现状**：

| 环节 | 实现 | 说明 |
|---|---|---|
| 稠密通路 | `QdrantVectorIndex` | 走 Qdrant **REST API**（不引入 gRPC + protobuf 全家桶）；写入 / 召回 / 删除齐备；payload 字段与 ES mapping 同名同义 |
| 关键词通路 | `EsKeywordIndex` | ES BM25 + IK 分词；插件缺失时降级为内置分词器 |
| 过滤条件 | `VisibilityFilterFactory` | **唯一构造点**：可见范围 → 一份 `Map`，两路共用；数组字段一律「任一命中」；**空集合不产出条件**（空数组等于「无限制」，由回表兜底） |
| 回表校验 | `JdbcChunkRepository` + `RetrievalService` | 批量 `WHERE chunk_id IN (?, ?, ...)`（无 N+1）；校验状态 / 版本 / 租户 / 业务域 / 标签 / 授权组；**返回正文取自权威源**，不取索引 |
| 降级 | `RetrievalOrchestrator` | 通路内再分**向量通道**：主通道失败 → 切备用通道（用它自己的 collection，`vector_source` 标注）；通道全挂 → 走另一条通路；两路皆失败 → 返回空集并标 `mode=NONE`，**不编造结果** |
| 审计 | `RetrievalAuditService` | 写 `audit_query_log`（用户、租户、两路候选数、存活数、被剔除分片与原因、耗时、降级标记、**实际生效的向量通道 `vector_source`**）；**写入失败只记日志，不影响检索结果**；**不落任何凭证明文** |
| 接口 | `RetrieveController` | `POST /api/v1/retrieve`；请求体 `{query, topK, bizDomain?}`；响应 `{chunks, mode, degraded, vector_source}`（`vector_source` = 实际生效的向量通道，向量通路未生效时为 null）；身份缺失 401、参数非法 400、越权 403；`topK` 受上限保护（默认 50） |
| 业务域收窄 | `bizDomain` 请求参数（可选） | 与按身份算出的可见域**求交集，只能收窄不能扩大**；不在可见范围内返回 **400**（明确报参数非法，而非静默返回空集）——供 MCP 工具的 `docGroup` 过滤使用 |
| Embedding | `HttpEmbeddingProvider` + `VectorChannel` | 对接**OpenAI 兼容协议**（百炼 compatible-mode 与本地 Ollama `/v1/embeddings` 同一份实现）；**多通道容灾**：通道 = 模型 + 与其向量空间匹配的 collection，主通道不可用自动切备用（`vector_source` 标注实际通道，`degraded=true`）；所有通道都不可用 → 降级为关键词召回 |
| 向量写入 | `ChunkVectorWriter` | 分片正文 → **各通道各自的 Embedding** → **各通道各自的 Qdrant collection** → **标记 `vector_indexed=1`**；顺序不可反（先标记会让对账误判「已入向量库」，表现为召回率莫名偏低）；**全部通道失败**才向上抛 → 消息不确认 → 重投（单通道失败不阻塞入库，缺口由回填任务补齐） |

> ⚠️ **批量 IN 的占位符必须显式生成**：`JdbcTemplate` 在「`IN (?)` + 数组参数」下
> **不会**把 SQL 改写成对应数量的占位符（实测抛
> `Parameter index out of range (2 > number of parameters, which is 1)`）。
> 单个参数时恰好不报错，**批量场景才炸**——而「一次召回 N 条」是常态。
> 现统一由 `com.holarag.core.sql.InClause.placeholders(n)` 生成 `IN (?, ?, ...)`；
> 受影响的三处：回表（`JdbcChunkRepository`）、授权组查询（`JdbcAclRepository`）、
> 权威源分片读取（`JdbcChunkIndexSource`）。

> **向量通路的启用前提**：代码链路已打通（Embedding → Qdrant → `vector_indexed=1`），
> 但**百炼 api-key 与 Qdrant 需先部署到位**；在此之前分片停在 `vector_indexed=0`，
> 检索走关键词通路（`mode=keyword_only`），链路可用但召回质量受限。
>
> **启用本地备用通道（Ollama）**时，api-key 缺失不再是阻塞项——主通道会直接失败并切到备用通道；
> 但**必须先回填备用 collection**（见 §2.3.1「启用备用通道的操作清单」），
> 否则故障转移会切到一个空索引，返回 0 条。

#### 2.4.1 权限语义与过滤条件映射

> 详见 §7.1 的权限模型。检索链路只依赖下表的三类过滤字段。

| 过滤字段 | 语义 | 索引层表达 | 回表校验 |
|---|---|---|---|
| `biz_domain` | 业务域（租户内） | payload keyword，前置过滤 | 等值 |
| `permission_tag` | **任一命中即可见（OR）** | payload 数组 + `MatchAny` | JSON 数组交集非空 |
| `acl_group` | 授权组，**组间 OR、组内 AND** | payload 数组 + `MatchAny` | 组可见性交集非空 |

> **反模式警告**：不要使用「用户须持有文档全部标签」的 AND 语义。Qdrant filter 没有「数组包含全部元素」的算子，`MatchAny` 只能是 OR；用 AND 会导致前置过滤放进大量无权分片，回表再全部剔除，最终 top_k 被挤空——故障表现为召回率断崖下跌而非报错，定位成本极高。

### 2.5 数据同步与一致性

#### 2.5.1 新增 / 更新（增量）

```
文档上传 → 鉴权（网关凭证 + 最终用户身份）
→ 上传安全校验（大小上限 / 扩展名白名单 / 魔数确认 / 伪装检测）
→ 原始文件落对象存储（MinIO）；MySQL 只存 object_key
→ RocketMQ 事务消息：发送半消息(half message) {tx_id, doc_id, version, UPSERT}
→ 执行本地事务（同一 MySQL 事务内）：
     doc_info 写 PENDING、version+1
     tx_log 写 status=COMMITTED、tx_id、version
→ 提交本地事务 → 通知 Broker COMMIT
→ 接口返回 202 + doc_id（**不等解析**）
→ Broker 投递消息给解析侧消费组
→ 消费线程把解析任务投到 ingestExecutor 后即确认消息
→ 解析清洗 → 计算 content_hash
→ ChunkerRegistry 选择策略切分得到 Chunk 列表
→ 写入 MySQL chunk 表（新 version），vector_indexed=false
→ 失效同 doc_id 下 version < 当前 version 的旧 chunk：
   MySQL 置 status=DELETED + 投递索引删除事件
→ 逐分片投递索引写入事件（UPSERT）→ 索引消费组写 ES 与向量库
→ Embedding 生成向量
→ VectorIndex.upsertBatch(chunkId, vector, filterTags)
→ 更新 MySQL chunk 记录 vector_indexed=true
→ 更新 doc_info status=ACTIVE
```

> **解析为什么放在消费端**：上传请求线程被大文件解析占住会直接击穿 Web 容器线程池，
> 且与 §7.2 第 3 项「解析在独立 `ingestExecutor` 执行」的精神冲突。代价是
> 上传时拿不到正文指纹——`doc_info.content_hash` 在解析前是占位值（全 0），
> 解析成功后回填；**查重查询必须限定 `status='ACTIVE'`**，否则未解析文档会互相误判为重复。
>
> **两个主题、两个消费组**：文档变更事件（`hola_rag_doc_change` / 解析侧）与分片索引事件
> （`hola_rag_chunk_index` / 索引写入侧）分开——同一消费组内消息是负载均衡的，
> 两类消息共用主题会互相「偷」对方形状的消息。

**幂等与顺序**：

- 事件携带 `version`；消费时与 `doc_info.version` 对比，**旧版本直接 ACK 丢弃**，新版本才处理；
- `chunk_id` 由内容哈希派生（§2.3.2），重复消费同一版本只会覆盖写，不会产生重复分片；
- **必须做「旧 chunk 失效」这一步**：文档内容变更后，旧的 chunk 行与旧向量若不显式失效，会持续参与召回，导致用户看到已删除的旧内容。这是 V1.0 必修项，不是 P1 优化项。

**RocketMQ 事务消息（MySQL 与 MQ 双写一致性）**：

> 原方案「写 MySQL → 发 MQ」两步非原子：MQ 发送失败时文档永远停在 PENDING 且无补偿。采用 RocketMQ 事务消息后，投递由 Broker 保证，业务侧只需保证**本地事务结论可回查**。

| 时序 | 动作 | 说明 |
|---|---|---|
| ① | 发送半消息（half message） | Broker 暂存，对消费者不可见；消息 keys 写入 `tx_id` |
| ② | 执行本地事务 | **同一 MySQL 事务**内写业务表 + `tx_log(status=COMMITTED)`；成功则通知 Broker COMMIT，失败则 ROLLBACK |
| ③ | Broker 投递 | 消费者可见并消费 |

**回查（checkLocalTransaction）**：

> Producer 在 ② 与 ③ 之间宕机时，Broker 会发起回查，要求给出确定结论。**结论必须来自持久化状态**，不能依赖内存变量——服务重启后内存态已丢失，回查无从判断。

| 回查时 `tx_log` 查询结果 | 返回 | 理由 |
|---|---|---|
| 存在且 `status='COMMITTED'` | `COMMIT_MESSAGE` | 本地事务确实已提交 |
| 存在且 `status='ROLLBACK'` | `ROLLBACK_MESSAGE` | 本地事务确实已回滚 |
| 查不到记录 | `UNKNOWN` | **不武断回滚**。可能是本地事务仍在进行中或尚未落库，返回 UNKNOWN 让 Broker 按 `transactionCheckInterval` 继续回查 |

**关键约束与已知边界**：

1. `transactionCheckMax` 默认 15 次、`transactionCheckInterval` 默认 60s → **回查超限后 Broker 丢弃消息**。因此回查实现必须查主库（不能读从库，复制延迟会导致误判 ROLLBACK），且 `tx_log` 必须在业务事务内落库；
2. **事务消息不支持延时消息与批量消息**。§7.2 要求的「消费失败后延迟重投」须用普通消息实现（重投走 `mq_idempotent` 去重 + `tx_log` 幂等键），不可用事务消息；
3. **事务消息的 Producer Group 不可与其他类型消息共用**，需独立配置 `rag-tx-producer-group`；
4. 回查超时链路仍有静默丢弃窗口，因此**保留 PENDING 补偿扫描**（下方）作为第三道兜底；
5. `tx_log` 是**事务状态表**而非待投递队列——没有 `status=PENDING/SENT` 的投递状态机，不需要 Relay 轮询组件。

**PENDING 补偿扫描（第三道兜底）**：

> §2.5.4 的对账任务比对的是 chunk_id 集合，发现不了「文档根本没进 chunk 表」这种整链断流。补偿扫描专门覆盖它：

| 项 | 说明 |
|---|---|
| 扫描条件 | `doc_info.status='PENDING'` 且 `updated_at` 超过阈值（默认 10 分钟） |
| 判定 | 该 `doc_id` 在 `tx_log` 中存在 `COMMITTED` 记录 → 说明事务已提交但消息未被消费（回查超限或消费失败），**重新投递** UPSERT 消息 |
| 兜底 | `tx_log` 中无对应记录 → 事务未提交，文档本不该处于 PENDING，告警人工介入 |
| 索引支撑 | `doc_info(status, updated_at)` + `tx_log(aggregate_id, version, operation)` |

> 补偿扫描是**兜底而非主链路**。主链路由 RocketMQ 事务消息保证，扫描只是覆盖「回查超限丢弃」这个理论窗口。

**实现现状（已落地）**：

| 项 | 实现 | 说明 |
|---|---|---|
| 扫描 | `PendingCompensationScanner` | 按 `doc_info(status='PENDING' AND updated_at < 阈值)` 扫描，默认阈值 10 分钟、单批 100 条，按 `updated_at` 升序（最滞留的先处理） |
| 判定 | 批量查 `tx_log(aggregate_id, version, operation='UPSERT', status='COMMITTED')` | 有记录 → 事务已提交但消息未被消费 → **重新投递**；无记录 → 事务未提交 → **告警并计入人工介入清单**，不投递 |
| 重投方式 | **普通消息**（`MessageSender`），非事务消息 | 事务消息不支持批量/延时；且重新投递若走事务消息会再次写 `tx_log` 并撞唯一键 `(aggregate_id, version, operation)` |
| 幂等 | 沿用既有机制 | 分片按内容寻址（`chunk_id = UUIDv5(doc_id+content_hash+occurrence_no)`）+ 消费端 `mq_idempotent`：重复投递不产生重复分片 |
| 多实例互斥 | `PendingCompensationTask` + `TaskLock`（`JdbcTaskLock`，MySQL 共享存储） | 进程内锁在多实例下无效；未拿到锁的实例直接跳过 |
| 触发频率 | `rag.ingest.pending-scan-interval-ms`（默认 5 分钟） | 文档离开 PENDING 前会按扫描周期持续被「戳」——这是兜底的预期行为，下游幂等 |

> **仍需注意**：滞留文档在离开 PENDING 前会被周期性重新投递并**重新解析**（大文档有解析成本）。
> 这正是「消费端真的坏了」时希望看到的行为，但解析成本会重复发生——监控应关注人工介入告警计数。
> **PARSING 状态卡死**（进程在解析中崩溃）当前不在扫描范围内，由对账任务与任务状态机覆盖。

#### 2.5.2 删除流程

```
删除请求 → MySQL 文档主表 status=DELETED（软删除）
→ RocketMQ 事务消息：半消息 {tx_id, doc_id, version, DELETE}
→ 本地事务：doc_info 写 DELETED + tx_log 写 COMMITTED → 通知 COMMIT
→ RAG 消费事件，调用 VectorIndex.deleteByFilter(doc_id=xxx)
→ 同时 MySQL 侧将全部 chunk 置 status=DELETED
```

> **实现说明**（`DELETE /api/v1/admin/documents/{docId}`，见 §2.11）：
> ① 文档状态变更、**全部分片失效**与 `tx_log` 写入在**同一事务**内；
> ② 文档版本 +1——删除后若有一条更早的 UPSERT 事件在途，消费端按版本判定丢弃，
> 被删除的文档不会被旧事件复活；
> ③ 消费端按操作类型分流：DELETE 事件查出该文档的全部分片并投递分片删除事件，
> 索引侧删除前**再以权威源分片状态复核**（分片已重新生效则不删），
> 避免过期的删除事件把恢复后的内容从索引里抹掉。

> 向量库删除允许异步延迟；查询链路 MySQL 回表会过滤 DELETED 数据，向量库没删干净不影响业务正确性。
>
> **注意**：MySQL 侧的 chunk 失效必须与向量库删除**同批执行**，不能只做后者。否则回表仍会查到 status=ACTIVE 的分片，删除语义失效。

#### 2.5.3 全量重建索引

1. 手动 / 定时触发全量重建任务；
2. `VectorIndex#createCollection` 创建全新 Qdrant collection（维度取自 `index_version` 表）；
3. 遍历 MySQL 所有 `status=ACTIVE` 且 `vector_indexed=true` 的有效 chunk；批量向量化，`upsertBatch` 写入新 collection（**仅 status=ACTIVE 的分片，历史版本分片不参与重建**）；
4. **重建窗口期增量双写**：MQ 增量事件同时写入旧 collection 与新 collection；
5. 重建完成，做数据比对补齐遗漏分片；
6. `VectorIndex#switchAlias` 使用 Qdrant 别名原子切换：业务流量切向新 collection；
7. 延迟一段时间后清理旧 collection。

> **触发场景与成本**：
> - **修复索引脏数据 / 换 collection**：仅重建 collection，复用已有向量，成本 = 遍历 + upsert；
> - **更换 Embedding 模型**：新旧向量空间不兼容，必须重新向量化全部 chunk，成本 = 全量 Embedding 调用，是重建中唯一的重资产场景，**必须先在 §7.5 第 1 项的限速与错峰机制下灰度**；
> - 重建期间新旧 collection 的写入需按 `index_version` 区分，chunk 的 `index_version` 字段标记其向量归属（§7.5 第 4 项），**防止新旧向量混检**。

#### 2.5.4 三层一致性兜底

1. MQ 增量事件：正常业务数据流；
2. **定时对账任务**：比对 MySQL 有效 `chunk_id` 集合与 Qdrant 中 `chunk_id` 集合（经 `VectorIndex#scrollIds` 游标枚举）；找出缺失、多余、状态不一致分片，自动修复。**对账必须区分三类差异**：
   - **缺失**：MySQL 有 ACTIVE 且 `vector_indexed=true`，Qdrant 无 → 补写向量；
   - **多余**：Qdrant 有，MySQL 无 ACTIVE 记录 → 删除向量（通常是删除/更新未清理干净）；
   - **状态不一致**：MySQL `vector_indexed=false` 但 Qdrant 有 → 说明是写向量成功后未回写标记，以 MySQL 为准补标记或重写；
   - 差异数超过阈值（> 0.1% 或绝对数 > 100）**必须告警，不允许静默修复**（详见 §7.5 第 2 项）；
3. **全量重建**：对账无法修复时的兜底手段。

### 2.6 MCP-Servers 工具层

工具定义 `retrieve(query: string, top_k?: int, biz_domain?: string)`：

1. MCP Client 发起 `tools/call` 调用 retrieve；
2. mcp-servers 内部 WebClient 调用 RAG 核心应用 `POST /retrieve`，**透传身份头**（`X-User-Id` / `X-User-Scopes`，由网关注入，见 §7.1.1）；
3. 将 RAG 返回的 chunk 列表转换为 MCP 协议工具结果，完整携带来源引用信息；
4. 设置 HTTP 超时；RAG 应用不可用返回错误，**禁止本地伪造检索结果**。

> 重要：mcp-servers 不能嵌入解析、分块、向量逻辑，仅代理转发。
>
> **工具签名中的 `biz_domain` 仅为收窄条件**：最终可见范围 = 服务端解析的权限集合 ∩ 客户端传入条件，客户端无权扩大范围（§7.1）。`permission_tag` / `acl_group` **不出现在工具签名中**，一律由服务端解析。
>
> **用户身份不出现在工具签名中**：与 DubheHub 的 scope 模型一致，`owner_param`（如 `biz_domain`）是**资源维度**参数，可作为 scope 模板占位符；而**身份维度**（`userId`）必须来自网关注入的请求头。若把 `userId` 放进 MCP 工具入参，调用方可任意指定，等于自证身份，行级权限即刻失效。
>
> **与 DubheHub 网关的对接形态**（二选一，按 DubheHub 侧路由配置决定）：
>
 | 形态 | 路径 | 说明 |
 |---|---|---|
 | **网关直连**（推荐） | DubheHub APISIX `/agent/v1/mcp/hola-rag-tools*` → mcp-servers `POST /gateway/mcp` | 网关注入 `X-MCP-Token` + `X-User-Id` + `X-User-Scopes`；`method` 直分发，RAG 工具在既有 `GatewayToolDispatcher` 注册 |
> | 标准 MCP | mcp-servers `POST /mcp`（`tools/call`） | 供本地调试与第三方标准客户端；**不注册网关路由**，此时无网关身份头，RAG 应用按「无身份」处理并拒绝或走受限模式 |
>
> 两种形态共用同一套工具实现，仅身份来源不同。

### 2.7 可观测性与监控告警

1. 业务指标
   - MQ 消费延迟、MQ 消息积压告警；
   - MQ 事务回查次数告警、补偿扫描命中数告警（§2.5.1）；
   - 文档解析失败数、切分失败数，支持重试告警；
   - MCP 工具调用耗时统计、错误率；
   - 检索链路耗时：鉴权、向量化、向量召回、关键词召回、RRF、rerank、回表各阶段埋点；
   - Qdrant 前置过滤后候选数量监控，告警过滤过狠导致召回不足；
   - **两路候选数分别监控**（向量 / 关键词），单路候选骤降说明索引或过滤异常。
2. 检索效果评估：维护 golden-set 测试数据集，定时跑批计算召回率、命中率，评估 RAG 效果；
3. Spring Boot Actuator 暴露健康检查；接入 Prometheus + Grafana。

### 2.8 数据库表关键字段约束

**文档主表 doc_info**

| 字段 | 说明 |
|---|---|
| doc_id | 主键 |
| tenant_id | 租户 ID，**NOT NULL**，所有查询强制携带该维度 |
| object_key | MinIO 原始文件 key |
| doc_type | 文档类型 |
| biz_domain | 业务域标签 |
| permission_tag | 权限标签，多标签 JSON 存储，语义为**任一命中即可见（OR）** |
| acl_group | 授权组 JSON 数组，语义为**组间 OR、组内 AND**；见 §7.1 |
| status | PENDING / ACTIVE / DELETED / PARSE_FAILED |
| content_hash | 文档指纹 |
| version | 版本号，单调递增，每次内容变更 +1 |
| doc_version_no | 生效版本号（§7.5 第 3 项的版本管理启用后回填） |
| prev_version_id | 上一版本 doc_id，用于回滚 |
| created_at / updated_at | 时间戳 |

**Chunk 分片表 doc_chunk**

| 字段 | 说明 |
|---|---|
| chunk_id | 主键，UUIDv5(doc_id + content_hash) 派生，内容寻址、幂等 |
| doc_id | 关联文档 id |
| chunk_text | 分片完整文本 |
| doc_type | 文档类型 |
| heading_path | 章节路径 |
| chunk_strategy | 分块策略名称 |
| biz_domain | 业务域 |
| tenant_id | 租户 ID，**NOT NULL** |
| permission_tag | 权限标签 JSON，OR 语义 |
| acl_group | 授权组 JSON 数组 |
| content_hash | 分片指纹 |
| vector_indexed | 布尔，是否写入向量库 |
| status | **ACTIVE / DELETED**，分片级生命周期；历史版本分片必须置 DELETED |
| version | 分片所属文档版本号，与 doc_info.version 对齐 |
| index_version | 所属索引版本（对应 `index_version` 表），防换模型后新旧向量混检 |

> 即使第一版暂不实现全量重建，`vector_indexed`、`content_hash`、`version`、`status`、`index_version` 必须提前设计。
>
> **`chunk_text` 不再需要 FULLTEXT 索引**：关键词召回改由 Elasticsearch BM25 承担（§2.3.3），MySQL 侧已由迁移 `V5__drop_mysql_fts.sql` 移除该索引，避免双份正文与写放大。

### 2.9 完整表清单

> 第一节仅覆盖检索主链路，以下为全量配套表。**标注「V1.0 必需」的表必须在第一版建好**，不得以「后续再加」为由推迟——权限相关表与审计表的缺失无法通过 ALTER 补齐历史数据。
>
> **DDL 已落地**：本清单对应的建表脚本位于 `src/main/resources/db/migration/`，按 Flyway 命名约定组织：
>
> | 脚本 | 包含表 |
> |---|---|
> | `V1__core_schema.sql` | `doc_info`、`doc_chunk` |
> | `V2__auth_audit.sql` | `acl_group`、`acl_user_group`、`audit_query_log` |
> | `V3__tx_message.sql` | `tx_log`（事务消息本地事务日志）、`mq_idempotent`、`index_version` |
> | `V4__ops_governance.sql` | `reconcile_report`、`rebuild_task`、`ingest_task`、`dlq_review` |
> | `V9__embedding_failover.sql` | `chunk_vector_state`（通道级向量写入状态）、`audit_query_log.vector_source` |
> | `V10__task_lock_table.sql` | `shedlock`（定时任务互斥锁表） |
>
> 迁移脚本位于 `rag-web/src/main/resources/db/migration/`，由应用启动时的 **Flyway** 统一执行（`baseline-on-migrate=false`，schema 完全由版本管理）。已在本地 `hola_rag` 实例验证：约束拒绝、级联删除、JSON 权限交集、Flyway 全量迁移均实测通过。变更记录见 OpenSpec `init-mysql-schema`。

| 表名 | 用途 | 落地版本 | 关联章节 |
|---|---|---|---|
| `doc_info` | 文档主表 | V1.0 必需 | §2.8 |
| `doc_chunk` | 分片表（V5 起移除 FULLTEXT 索引） | V1.0 必需 | §2.8、§2.3.3 |
| `acl_user_group` | 用户/主体 → 授权组映射 | **V1.0 必需** | §7.1 |
| `acl_group` | 授权组定义（组内 AND 语义载体） | **V1.0 必需** | §7.1 |
| `audit_query_log` | 检索审计（trace_id、调用方、召回/过滤明细） | **V1.0 必需** | §7.1 |
| `tx_log` | RocketMQ 事务消息本地事务日志（回查依据） | **V1.0 必需** | §2.5.1 |
| `mq_idempotent` | MQ 消费幂等（`msg_id` 唯一索引） | V1.1 | §7.2 |
| `ingest_task` | 解析/切分/向量化任务状态机与重试 | V1.1 | §7.5 |
| `index_version` | Embedding 模型、维度、collection 与版本绑定 | V1.1 | §7.5 第 4 项 |
| `reconcile_report` | 对账差异报告 | V1.2 | §7.5 第 2 项 |
| `rebuild_task` | 全量重建进度游标（支持暂停/续跑） | V1.2 | §7.5 第 1 项 |
| `dlq_review` | 死信队列人工查看与重投记录 | V1.2 | §7.2 |
| `chunk_vector_state` | 通道级向量写入状态（分片 × 通道）——备用索引的**缺口表**与覆盖率来源 | V1.1 | §2.3.1 |
| `shedlock` | 定时任务互斥锁（多实例同一时刻只允许一个实例执行） | V1.1 | §7.7.2 |

> **表设计的两个硬性约束**：
> 1. `tenant_id` 在 `doc_info` 与 `doc_chunk` 上均为 **NOT NULL**，且所有检索查询强制携带租户维度，不依赖调用方自觉传参；
> 2. `doc_chunk.permission_tag` / `acl_group` 与 `doc_info` 保持一致，由写入链路单点维护，不允许业务代码各自拼装。

### 2.10 写入通路的另外两条入口

> 基址 `/api/v1/documents`，与文件上传同属写入通路。**授权口径与文件上传一致**
> （业务域在可见范围内即可，不额外要求 `kb:{业务域}:write`）——
> 那条写授权是给管理面的「改既有内容」用的，新增一份内容不需要。

| 方法 | 路径 | 入参 | 说明 |
|---|---|---|---|
| POST | `/api/v1/documents/crawl` | `{url, bizDomain, title?, ownerDept?, permissionTags?, aclGroups?}` | 抓取网页正文并入库 |
| POST | `/api/v1/documents/text` | `{title, content, bizDomain, ownerDept?, permissionTags?, aclGroups?}` | 粘贴文本并入库 |

**写入口的共同约束**：

- **先判定后动作**：身份鉴权与业务域可见范围判定在**任何网络访问或数据写入之前**完成；
  越权请求既不发起网络访问，也不产生任何数据；
- **正文以 Markdown 形态入库**：抓取正文已由 `WebCrawler` 提取并降噪，
  存原始 HTML 会让解析端重复提取一遍，还把脚本与样式带进切分；
  Markdown 让解析端走结构感知切分（章节路径得以保留）；
- **标题三段兜底**：请求指定的标题 > 网页 `<title>` > URL——网页可能没有标题，
  而标题是管理列表里唯一的可读标识；
- **抓取并发有上界**：抓取占用请求线程且最长可达超时上限，
  独立舱壁 `webCrawl`（默认并发 4）把并发压住，洪峰时快速返回 429 而不是打满 Web 容器线程池。

**抓取失败时的错误语义**（分清「谁的错」）：

| 状态码 | 含义 | 场景 |
|---|---|---|
| 400 | 请求不合法 | URL 缺失；协议不被允许；解析到内网地址；重定向目标被拒 |
| 413 | 内容或资源超限 | 粘贴正文超限；响应体超限；重定向次数超限 |
| 422 | 目标内容不可入库 | 网页正文为空 |
| 502 | 上游抓取失败 | HTTP 非 2xx / 网络错误 |
| 504 | 上游超时 | 抓取未在超时上限内完成 |
| 429 | 限流 | 租户写入配额超限；抓取并发超限 |

> 抓取的**安全边界**（协议白名单、禁止内网地址含重定向复检、响应体与超时上限）
> 见 §7.1「网页抓取 SSRF」——该节的要求在本次变更中第一次有了真实的调用方。

### 2.11 知识库管理面接口

> 基址 `/api/v1/admin/documents`，与既有 `/api/v1/documents`（上传 / 状态查询）并存，既有接口路径与返回结构不变。
>
> **迁移背景**：RAG 引擎从 mcp-servers 迁出时，原 `KbDocAdminController`（`/rag/admin/doc/*`，9 个端点）随 RAG 代码一并删除，
> 管理面一度没有落点；本节是该能力的落点（OpenSpec 变更 `add-document-admin-api`）。

**端点**：

| 方法 | 路径 | 说明 | 成功状态码 |
|---|---|---|---|
| GET | `/api/v1/admin/acl-context` | **可见范围上下文**：调用方可见的业务域 / 授权组 / 租户 / 权限标签（前端下拉据此渲染） | 200 |
| GET | `/api/v1/admin/documents/page` | 分页列表：`bizDomain` / `status` / `keyword` / `page` / `size` | 200 |
| GET | `/api/v1/admin/documents/{docId}` | 详情（元数据 + 生效分片数） | 200 |
| PUT | `/api/v1/admin/documents/{docId}` | 编辑元数据（标题 / 业务域 / 归属部门 / 权限标签 / 授权组） | 202 |
| DELETE | `/api/v1/admin/documents/{docId}` | 软删 | 202 |
| POST | `/api/v1/admin/documents/{docId}/restore` | 恢复（仅对已删除文档生效） | 202 |
| POST | `/api/v1/admin/documents/{docId}/reindex` | 重建索引（单文档粒度） | 202 |

**错误语义**（各归其位，后台要能分清不同的问题）：

| 状态码 | 含义 | 触发场景 |
|---|---|---|
| 401 | 缺少最终用户身份 | 网关未注入 `X-User-Id`（**不降级为匿名可读**） |
| 403 | 越权 | 业务域不在可见范围；缺少 `kb:{业务域}:write` 写授权；租户归属歧义 |
| 404 | 文档不存在**或不可见** | 两者不可区分——403 等于确认了该文档存在 |
| 409 | 状态冲突 | 对非已删除文档执行恢复；版本被并发改动 |
| 400 | 参数不合法 | 分页参数越界；按不可见业务域筛选 |

**读写授权口径不同（刻意为之）**：

- **读取**范围由授权映射推导（`acl_user_group` → `acl_group` → 业务域），scope 只能收窄；
- **写入**额外要求网关注入的 scope 中含 `kb:{业务域}:write`。写操作改变权威源与索引，
  影响面超出「能不能看到」——业务域与授权组常是多人共享的可见范围，
  删除类操作不该由可见性隐含授权。

> **scope 语法与网关同构**：`{domain}:{resource_id}:{action}`，claim 侧任一段可为 `*` 通配
> （与 DubheHub 的 `scope_authz.scope_matches` 同一套规则）。因此 `kb:*:write`
> 覆盖全部业务域的写授权，`kb:{业务域}:write` 只覆盖该业务域。
> **通配只放宽功能授权，不放宽数据权限**：即便持有 `kb:*:write`，
> 目标文档的业务域仍须在调用方的可见范围内（由授权映射推导），两道闸门是「与」的关系。
>
> **通配的可见范围语义**：scope 的业务域段为 `*` 时表示「全部业务域」，
> **不做收窄**（以授权映射为准）。若把 `*` 当字面域处理，与授权组求交后得到空集——
> 用户拿着最宽的令牌反而什么都看不到（`GatewayIdentityResolver.scopeDomains`）。
>
> **网关侧配套**（DubheHub OpenSpec 变更 `add-agent-scope-grant`，已交付）：
> 网关**本身一直会注入** `X-User-Scopes`（取自令牌的 `scopes` claim，OBO 委托模式下取用户令牌的），
> 真正缺的是**签发侧**——`POST /internal/agent/token` 此前「要什么给什么」，
> 任何能访问该内网端点的服务都能签出 `kb:*:write` 这类令牌。该变更已补上
> **按 agent 的 scope 授权白名单**（`t_agent_scope_grant`，默认 fail-safe：未授权即拒绝签发），
> 并在 DubheHub 侧登记了 scope 词表。**调用方仍需持有** `kb:{业务域}:write`
> （或已登记的 `kb:*:write`），否则引擎侧一律 403——缺授权即拒绝，不降级为匿名可写。

**四种写操作的统一实现**：编辑 / 软删 / 恢复 / 重建索引都落成
「**版本递增 + RocketMQ 事务消息**」，由既有入库流水线重新执行解析 → 切分 → 索引：

| 操作 | 权威源变更（同事务） | 事务消息 | 后果 |
|---|---|---|---|
| 编辑 | 元数据字段 + **生效分片失效** + 版本 +1 | UPSERT | 重新入库 → 分片上的业务域 / 权限字段随之更新 |
| 软删 | 文档 `DELETED` + **全部分片 `DELETED`** + 版本 +1 | DELETE | 索引侧清理该文档分片 |
| 恢复 | 状态回到 `PENDING` + 版本 +1 | UPSERT | 重新入库产出分片与索引项 |
| 重建索引 | 状态回到 `PENDING` + 版本 +1 | UPSERT | 同上（重跑解析切分，两侧索引与权威源重新对齐） |

> **为什么软删要连分片一起失效**：回表按 `doc_chunk.status='ACTIVE'` 过滤，
> 只改文档不改分片等于没删。两件事放在同一事务里，是为了让「文档已删但分片仍生效」
> 这种状态在物理上无法出现。
>
> **为什么编辑也要在同一事务内失效旧分片**：权限字段变更是「收窄可见范围」的操作。
> 若旧分片继续生效，重新入库的窗口里旧权限仍然可用——**收窄权限却仍可见**，
> 比报错更糟。失效后文档在重新入库完成前处于「不可检索」，完成后按新权限恢复。
>
> **为什么恢复要重新入库而不是把旧分片改回生效**：分片内容寻址，重新入库才会产出
> 与权威源一致的索引项；直接改状态会让索引与正文脱节。
>
> **重新入库的分片会重新生效**：`doc_chunk` 的写入是 `ON DUPLICATE KEY UPDATE`，
> 必须同时复位 `status`——否则恢复后会出现「文档 ACTIVE、分片 DELETED」的空洞，
> 表现为搜不到而非报错。

**实现现状**：

| 环节 | 实现 | 说明 |
|---|---|---|
| 列表 / 详情 | `AdminDocumentRepository` | 范围收窄在 **SQL 里**（租户 + 可见业务域 WHERE 条件），不把全租户文档拉进内存再过滤；列表默认排除已删除文档 |
| 标题 | `doc_info.title`（`V7` 迁移） | 上传时由文件名去扩展名推导；列表支持标题关键字筛选（`LIKE`，关键字里的 `%` / `_` 按字面转义） |
| 编排 | `DocumentAdminService` | 可见范围收窄 → 授权判定 → 权威源变更 → 事务消息投递 |
| 写授权 | `AdminScopeChecker` | 精确到业务域：`kb:{业务域}:write`（通配语义见本节开头） |
| 操作审计 | `AdminAuditService` | 四个写操作（编辑 / 软删 / 恢复 / 重建索引）**全部留痕**到 `audit_admin_log`：谁、何时、对哪个文档、做了什么、结果如何；**被拒的尝试也留**；审计写失败不影响操作本身 |
| 可见范围收窄 | `GatewayIdentityResolver` | scope 只能收窄；业务域段为 `*` 视为「全部业务域」不收窄（与网关 claim 通配语义一致） |
| 写入闸门 | `DocumentIngestWriter` | 三条写入口共用的唯一闸门：业务域可见性 + **授权组归属**（指定组必须属于调用方，否则 403）+ 租户配额；**权限标签兜底**（未指定时按「指定授权组的标签 → 调用方可见标签」推导——空标签集与任何可见标签集都无交集，会让分片对所有人不可见） |
| 可见范围上下文 | `AdminAclContextService` | 只读出口：把授权映射算出的业务域 / 授权组 / 租户 / 权限标签交给前端，**前端下拉以引擎为准**（引擎的 `biz_domain` 是数据驱动的，前端自带词表会对不上——选出的域可能不在可见范围内，上传被 403；编辑时甚至会把业务域悄悄改掉） |
| 文档与事务日志 | `DocumentMetadataRepository` | 文档状态变更、分片失效、`tx_log` 写入在**同一事务**；版本乐观校验防并发覆盖 |
| 事务消息 | `TxMessageProducer` | 本地事务抛异常时**回滚**半消息——否则它会一直挂在 Broker 上被反复回查直至丢弃 |
| 删除事件 | `DocumentChangeHandler` | 按操作类型分流：DELETE → 投递分片删除事件清理索引；UPSERT → 走解析入库；已删除文档的写入事件丢弃 |
| 索引侧删除 | `DocumentIndexConsumer` | 删除前**以权威源为准**：分片已重新生效则不删，避免过期的删除事件抹掉恢复后的内容 |

#### 2.11.1 前端（chatte）改造映射表

> 旧管理接口随 mcp-servers 的 RAG 代码删除（`/rag/admin/doc/*`，9 个端点）后，
> 前端（chatte）必须改指本节的管理面。
> **入口不再直连引擎，一律经 DubheHub 网关**：生产路由 R26 `/rag/api/(.*)` → 引擎 `/api/$1`。

**基址**：旧的 `RAG_API_BASE_URL`（直连 mcp-servers `:6400`）→ 新的 `<网关>/rag/api`
（开发环境经 Vite 代理 `/rag` 指向网关，不再指向 `:6400`）。

**端点映射**：

| 旧（mcp-servers） | 新（HolaRAG，经网关） | 变化 |
|---|---|---|
| （无，前端自带硬编码词表） | GET `/rag/api/v1/admin/acl-context` | 返回调用方可见的业务域 / 授权组 / 租户 / 权限标签；**下拉以引擎为准** |
| GET `/rag/admin/doc/page` | GET `/rag/api/v1/admin/documents/page` | 参数 `docGroup`→`bizDomain`、`pageSize`→`size`；新增 `keyword`（标题关键字）、`status`（字符串状态） |
| GET `/rag/admin/doc/detail?docId=` | GET `/rag/api/v1/admin/documents/{docId}` | 查询参数 → 路径参数 |
| POST `/rag/admin/doc/upload`（multipart） | POST `/rag/api/v1/documents`（multipart） | 表单字段 `docGroup`→**必填** `bizDomain`；新增**必填** `aclGroups`（授权组）；**标题由文件名推导**（引擎不接受标题字段） |
| POST `/rag/admin/doc/crawl`（表单） | POST `/rag/api/v1/documents/crawl`（JSON） | 体 `{url, bizDomain, title?, ownerDept?, permissionTags?, aclGroups?}` |
| POST `/rag/admin/doc/add` | POST `/rag/api/v1/documents/text`（JSON） | 体 `{title, content, bizDomain, ownerDept?, permissionTags?, aclGroups?}`（粘贴文本入库） |
| POST `/rag/admin/doc/update`（表单） | PUT `/rag/api/v1/admin/documents/{docId}`（JSON） | 体 `{title, bizDomain, ownerDept?, permissionTags?, aclGroups?}`；**只改元数据，不改正文**（正文变更需重新上传） |
| POST `/rag/admin/doc/delete` | DELETE `/rag/api/v1/admin/documents/{docId}` | 方法与路径都变 |
| POST `/rag/admin/doc/restore` | POST `/rag/api/v1/admin/documents/{docId}/restore` | 查询参数 → 路径参数 |
| POST `/rag/admin/doc/rebuild-bm25`（全量） | POST `/rag/api/v1/admin/documents/{docId}/reindex` | **粒度由全量改为单文档** |

**三处破坏性变更**（前端不同步改就直接失败）：

1. **鉴权**：旧管理接口**完全无鉴权**；新接口**必须携带用户令牌**（`Authorization: Bearer`）——
   网关据此注入身份头与共享凭证，缺身份一律 401，写操作还要求 `kb:{业务域}:write`，否则 403；
2. **请求形状**：表单参数 → JSON 体（crawl / text / update），路径参数化（detail / update / delete / restore）；
3. **语义**：状态由 `0/1` 改为 `PENDING / PARSING / ACTIVE / DELETED / PARSE_FAILED`；
   **详情不再返回正文**（引擎只给元数据与生效分片数），编辑也不再改正文。

**授权组是硬要求**：分片必须带 `acl_group`，否则引擎入库时拒绝该分片
（表现为「上传成功但搜不到」）。前端上传弹窗因此把授权组设为必填，
默认值取环境变量 `VITE_RAG_DEFAULT_ACL_GROUP`，并从 `acl-context` 端点取可见授权组做候选。

**落地状态**：chatte 前端改造已落地（`src/config/index.ts`、`src/api/knowledge.ts`、
`src/types.ts`、`src/components/UploadDocModal.tsx`、`src/pages/AdminDocListPage.tsx`），
类型检查与构建通过。

**端到端已跑通**（真实用户令牌 → 网关 R26 → 引擎）：

| 场景 | 结果 |
|---|---|
| 列表 / 详情（有写 scope 的用户令牌） | 200 / 200，返回结构见前端解析约定 |
| 编辑 / 软删 / 恢复 / 重建索引 | 202 / 202 / 202 / 202（`{docId, status, version}`） |
| 只读 scope 的写操作 | 403（`{code: FORBIDDEN}`） |
| 无令牌 | 401（网关拒绝，未到引擎） |
| 缺网关共享凭证 | 401（引擎 `GatewayAuthFilter` 拒绝外部伪造的身份头） |

> **网关侧两处写法（DubheHub 侧已修，实测踩坑）**：路由匹配用通配 `"/rag/api/*"`
> （APISIX 的 `uri` 是前缀匹配，正则字面量永不命中）；路径改写用
> `proxy-rewrite.regex_uri`（通配匹配不填 `$1`）；且 `R25` 的 `"/rag/*"` 必须移除，
> 否则先注册者胜出、请求永远到不了引擎。插件文件改完**要重启网关容器**
> （Lua 模块在 worker 启动时加载）。

> **知识库管理员需要两侧齐备**（缺任一侧即 403，fail-safe）：
> ① **用户中心标记** `kb_admin=1` → 签发的令牌携带 `kb:*:write`（功能授权）；
> ② **引擎侧授权映射** `acl_user_group`（用户 → 授权组 → 租户 / 业务域）→ 可见范围。
> 只做①不给②，引擎算不出可见范围，报「无法确定租户，拒绝操作」；
> 只做②不给①，令牌没有写 scope，写操作同样 403。

---

---

## 三、完整业务流程图

### 3.1 文档写入流程

```
文档/URL 输入（HTTP 上传接口）
    ↓
鉴权：网关凭证 X-MCP-Token + 最终用户身份 X-User-Id / X-User-Scopes
    ↓
上传安全校验：大小上限 / 扩展名白名单 / 魔数确认 / 伪装检测
    ↓
原始文件落对象存储（MinIO），MySQL 只存 object_key
    ↓
RocketMQ 事务消息：发送半消息 {tx_id, doc_id, version, UPSERT}
    ↓
MySQL 事务：写 doc_info status=PENDING、version+1
             写 tx_log status=COMMITTED
    ↓ 提交本地事务
通知 Broker COMMIT → 投递 MQ 消息(doc_id, version)
    ↓ 接口返回 202 + doc_id（不等解析）
解析侧消费组收到事件 → 解析任务投到 ingestExecutor
    ↓
解析加载（Tika 多格式解析 / jsoup 网页正文提取）+ 清洗
    ↓
文档 content_hash 指纹回填（解析前为占位值）
    ↓
按 doc_type 获取对应 Chunker 策略执行切分
    ↓
写入 doc_chunk 表（新 version）vector_indexed=false
    ↓
失效旧 version 分片：MySQL 置 status=DELETED + 投递索引删除事件
    ↓
逐分片投递索引写入事件 → 索引消费组写 ES 与向量库
    ↓
EmbeddingModel 生成向量
    ↓
VectorIndex.upsertBatch 写入 Qdrant
    ↓
更新 doc_chunk vector_indexed=true
    ↓
失效旧 version 分片：MySQL 置 DELETED + deleteByFilter
    ↓
更新 doc_info status=ACTIVE
```

### 3.2 查询检索流程

```
MCP Client
    ↓ MCP 协议 tools/call retrieve
mcp-servers（轻量代理层）
    ↓ HTTP POST /retrieve
      透传身份头 X-User-Id / X-User-Scopes（网关注入，见 §7.1.1）
RAG 核心应用
    ↓
GatewayIdentityResolver：解析网关注入的用户身份
    → 查 acl_user_group → 计算可见 tenant / biz_domain /
      permission_tag / acl_group 集合
    ↓
query 文本向量化（EmbeddingModel）
    ↓
并行执行：
  ① VectorIndex.query Qdrant ANN 召回
     （前置 filter：tenant + biz_domain + permission_tag + acl_group）
  ② KeywordIndex.search Elasticsearch BM25 召回（同构过滤条件）
    ↓
RRF 融合两路结果
    ↓
MySQL 批量回表校验 chunk 状态、版本、权限、授权组
    ↓【可选，默认关闭】Cross-Encoder rerank 精排
    ↓
组装结果：chunk 文本 + doc_id + source_uri + heading_path
    ↓
返回 → mcp-servers → MCP Client
```

### 3.3 删除流程

```
删除请求
    ↓
RocketMQ 事务消息：发送半消息 {tx_id, doc_id, version, DELETE}
    ↓
MySQL 事务：doc_info status=DELETED（软删除）
             doc_chunk 全部置 status=DELETED
             写 tx_log status=COMMITTED
    ↓ 提交本地事务
通知 Broker COMMIT → 投递 MQ DELETE 事件(doc_id, version)
    ↓ RAG 消费事件
VectorIndex.deleteByFilter(doc_id=xxx) → Qdrant 异步删除
    ↓
# 即使 Qdrant 删除延迟，查询链路回表会自动过滤已删除数据
```

> MySQL 侧的 chunk 失效与向量删除**同批执行**——只做后者会导致回表仍查到 status=ACTIVE 的分片，删除语义失效（§2.5.2）。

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
| 向量存储 | Qdrant + VectorIndex 抽象接口 | 支持 payload 前置过滤；封装接口后可替换其他向量库。**仅稠密检索** |
| 关键词召回 | Elasticsearch BM25 + KeywordIndex 抽象 | 真 BM25 相关性与可插拔中文分词（IK）；MySQL FTS 的 TF-IDF 变体 + ngram 切分质量不足。ES 为派生索引，MySQL 仍是权威源 |
| 融合位置 | 应用层 RRF（k=60） | 两路各自降级时仍可融合；Qdrant 原生 hybrid 的 k=2 非 RRF 标准值，且会绑死实现 |
| 治理逻辑存放 | MySQL + 应用层 | 业务逻辑不下沉向量库，更换向量库业务语义保持不变 |
| 检索过滤策略 | Qdrant 前置过滤 + MySQL 回表双重校验 | 前置过滤减少候选集；回表保证权限与状态绝对正确 |
| 权限语义 | permission_tag = OR；acl_group = 组间 OR / 组内 AND | AND 语义无法被 Qdrant filter 精确表达，必须落到授权组上（§2.4.1） |
| MCP 与 RAG 通信方式 | HTTP 接口 | 调试方便、技术栈解耦、mcp-servers 保持轻量、可独立部署 |
| 删除语义 | MySQL 软删除优先，向量库异步清理 | 查询正确性不依赖向量库即时删除，容忍删除延迟 |
| 一致性模型 | 最终一致；增量 MQ + 定时对账 + 全量重建三层兜底 | 兼顾写入性能，同时提供数据修复手段 |
| 分块策略架构 | ChunkerRegistry 按 doc_type 路由，递归分块兜底 | 表格、条款、FAQ 定制分块，长尾文档用兜底策略控制成本 |
| Embedding | Spring AI Alibaba `EmbeddingModel` 抽象 | 支持切换模型，模型版本变更触发全量重建 |
| Embedding 部署 | 私有化优先（bge-m3 / 1024 维） | 企业文档不出内网；公有云 API 需先完成数据出域评估（§7.1） |
| Web 技术栈 | Spring MVC（阻塞）+ 专用线程池 | JDBC / gRPC / HTTP 均为阻塞调用，WebFlux 收益低于复杂度 |
| MySQL→MQ 一致性 | RocketMQ 事务消息 + `tx_log` 事务状态表 + 回查 | 半消息 + 本地事务 + 回查三段式保证最终一致；回查结论取自持久化状态，不依赖内存 |

---

## 五、最小迭代启动路径

> 第一版优先跑通主干链路，高级特性后置迭代，但数据库关键字段一次性设计到位。

> **路线图原则**：§7 中标记 P0 的缺口（越权、稳定性）**不得后置到 V1.1/V1.2**。检索链路一旦对外暴露，无鉴权即为线上越权漏洞；无熔断即为线上雪崩。两者都必须与检索功能同批上线。

**V0.0 决策收口（建议 1~2 天，编码前必须完成）：**

1. 确认 §1.4 的 D1~D5 五项决策，尤其是 **BM25 落点（D1）** 与 **Embedding 部署形态（D3）**；
2. 定稿 §2.9 完整表清单的 DDL，尤其是 `acl_group` / `acl_user_group`；
3. 确定 Chunk 切分粒度与 Embedding 维度（影响 `chunk_id` 派生规则与后续全量重建成本）；
4. 搭建 golden-set 初始集（不少于 50 条 query + 标注），作为后续所有优化的评判基线。

**V1.0 主干必须实现（含 P0 安全与稳定性）：**

1. MySQL 表结构：`doc_info`、`doc_chunk`、`acl_group`、`acl_user_group`、`audit_query_log`、`tx_log`、`chunk_vector_state`，含 `vector_indexed`、`content_hash`、`version`、`status`、`index_version` 字段；
2. 基础文档加载解析（PDF、Word、Excel、HTML、Markdown、文本）——**实现为 Apache Tika + jsoup**（`spring-ai-document-reader-*` 在中央仓库不存在，方案已修正，见 §2.1）；✅ 已实现；
3. Chunker 策略框架，内置 Markdown 结构分块、递归字符分块（条款/FAQ/表格专项排在 V1.1）；✅ 已实现；
4. `VectorIndex` 抽象接口（含 `upsertBatch` / `deleteByFilter` / `scrollIds` / collection 管理）+ Qdrant 适配器实现；
5. `KeywordIndex` 抽象接口 + Elasticsearch BM25 实现（含 IK 分词与降级）；
6. Embedding 调用（OpenAI 兼容协议）、向量写入 Qdrant；——✅ **已实现，且支持多通道容灾**（`VectorChannel`：主通道=百炼、备用=本地 Ollama `qwen3-embedding:0.6b`；主通道不可用自动切备用，各自独立 collection 与熔断实例，响应标注 `vector_source`）；
7. HTTP 接口 `POST /retrieve`；向量召回 + 关键词召回 + 应用层 RRF 融合 + MySQL 回表校验；——✅ **已实现**（`POST /api/v1/retrieve` + `QdrantVectorIndex` 适配器 + 回表校验 + 检索审计 + **百炼 Embedding 向量写入**）；⏳ 部署前提：`DASHSCOPE_API_KEY` 与 Qdrant 就绪，否则检索降级为关键词通路；**启用本地备用通道（Ollama）时该前提变成「备用 collection 已回填」**（见 §2.3.1 操作清单）
8. mcp-servers 实现 retrieve 工具，调用 RAG HTTP 接口；
9. **【P0 安全】** 接入 DubheHub Agent 网关鉴权链路：网关注入 `X-User-Id` / `X-User-Scopes`，mcp-servers 透传至 RAG 应用；`GatewayIdentityResolver` 解析身份 → 查 `acl_user_group` → 计算可见范围。**接口不接收客户端传入的权限标签，用户身份不作工具入参**；`permission_tag`(OR) + `acl_group`(组间 OR / 组内 AND) 权限模型落地；审计日志写入 `audit_query_log`；——✅ **RAG 应用侧已实现**（`GatewayAuthFilter` + `GatewayIdentityResolver` + `AclRepository`）；✅ **mcp-servers 侧身份透传已落地**（工具层只做透传）；✅ **检索审计已落地**（`audit_query_log` 按 `user_id` 可还原一次完整检索；此前因写入时 `tenant_id` 恒为空被数据库拒绝，已修）；
10. **【P0 稳定性】** Resilience4j 熔断/超时/重试（每类依赖独立实例）；`retrieveExecutor` 与 `ingestExecutor` 物理隔离；降级矩阵（`degraded` + `mode` 字段）；`/retrieve` 限流与请求边界保护；
11. **【P0 正确性】** 文档更新时旧 version chunk 的失效流程（§2.5.1）；RocketMQ 事务消息 + `tx_log` 回查保证 MySQL→MQ 不丢事件；PENDING 补偿扫描兜底；
12. **【P0 文档写入安全】** 上传大小限制、扩展名白名单 + 魔数校验；网页抓取 SSRF 防护（协议白名单、内网 IP 拦截、重定向限制）——✅ 已实现：`UploadGuard`（大小/扩展名/魔数/伪装检测）、`SsrfGuard`（协议白名单、全 A 记录逐个校验、重定向复检）、`WebCrawler`（响应体/超时/重定向三重上限，连接固定到已校验 IP）；病毒扫描与解析沙箱见 §7.1 剩余项。**上传接口已接线**：`POST /api/v1/documents` 复用 `UploadGuard`，校验失败不落任何数据。

13. **【P0 知识库管理面】** 文档列表 / 详情 / 编辑 / 软删 / 恢复 / 重建索引——✅ 已实现（`/api/v1/admin/documents/*`，见 §2.11）：列表与详情按可见范围在 SQL 层收窄；写操作需 `kb:{业务域}:write` 授权；软删走 RocketMQ 事务消息（DELETE）并级联失效分片；⏳ 部署前提：DubheHub 注入功能 scope，否则管理写操作一律 403。

**V1.1 迭代：**

1. MQ 增量消费，文档写入异步解析切分；
2. 网页 URL 抓取解析；
3. 专项分块：表格、条款、FAQ；
4. Cross-Encoder 重排（独立服务，配置开关控制，默认关闭）；
5. `index_version` 表与索引版本绑定；
6. `ingest_task` 失败任务运营化（单条/批量重试）。

**V1.2 迭代：数据一致性与运维能力**

1. 定时对账任务，比对 MySQL 与 Qdrant chunk 集合，自动修复；
2. Qdrant 全量重建，别名切换；
3. 解析失败重试、监控告警、可观测指标埋点；
4. golden-set 评测检索效果；
5. **基于 golden-set 数据评估关键词召回质量**：对比 ES BM25 与向量通路的召回表现，按数据调整 `topK`、分词器与 `rrf-k` 参数。

> 注意：即使 V1.0 不做 MQ 异步，`vector_indexed`、`content_hash`、`version`、`status`、`index_version` 字段必须建好，避免后期 ALTER 大表迁移。权限相关表（`acl_group` / `acl_user_group`）与审计表（`audit_query_log`）更**无法事后补齐历史数据**，必须在 V1.0 建好。

---

## 六、风险与注意事项

1. **禁止把业务权限、文档状态完全交给向量库**，向量库只做性能优化，回表 MySQL 不可省略；
2. Qdrant 不存储完整 chunk 文本，chunk 内容全部读取 MySQL，减少向量库存储压力；**关键词召回因此落在 Elasticsearch**（§1.4 D1），ES 同样是派生索引，正文权威源始终是 MySQL；
3. Embedding 模型切换必须触发全量重建；新旧向量空间不兼容，不能增量更新；
4. MQ 事件幂等，依靠 version 做 last-write-wins，避免重复切分、重复向量化；
5. mcp-servers 禁止写任何 RAG 业务，所有检索逻辑下沉 RAG 核心应用；
6. 全量重建阶段增量事件双写，防止重建窗口期数据丢失；
7. 大文档分片数量大，向量化与向量写入要做批量处理，控制单批大小，防止内存与 Qdrant 压力；
8. **文档更新必须显式失效旧 version 分片**，否则历史内容持续参与召回（§2.5.1）；
9. **权限标签不得使用 AND 语义**，否则 Qdrant 前置过滤失效、召回率断崖下跌（§2.4.1）；
10. **双路召回的过滤条件必须同构**，任一路漏掉权限过滤会挤占 top_k 名额，表现为召回不足而非报错；
11. **MySQL → MQ 走 RocketMQ 事务消息**，`tx_log` 与业务写在同一事务内落库，回查只查主库；查不到记录时返回 UNKNOWN 而非武断 ROLLBACK；
12. Elasticsearch 的 IK 分词器插件依赖与集群容量需纳入压测；中文单字查询不命中，需在服务层降级处理；
13. **ES 索引的过滤字段必须是 `keyword`**（§2.4）：既有索引若被建成 `text`，过滤条件一条都命中不了，
    且现象与「向量通路降级」几乎一样——靠日志区分，故启动时校验 mapping 并自动重建回填；
14. **权限标签不允许为空集**：空标签集与任何可见标签集都无交集（OR 语义），
    分片会变成「谁也看不见的死数据」；写入闸门因此对未指定标签的上传按授权组标签兜底；
    仍为空时（授权组无标签且调用方无可见标签）保留空集并告警——
    这类分片对「有标签的读者」仍不可见，属过滤侧语义缺口，待定（放宽过滤面会动权限模型，不擅自改）。

---

## 七、待补齐能力

### 7.1 安全与权限（P0，当前最大缺口）

**缺口**：方案只做了「数据侧过滤」（Qdrant payload filter + 回表校验 permission_tag），但**没有调用方身份认证**。若 `/retrieve` 接口允许调用方自带 `permission_tag`、`biz_domain` 入参，任何内网调用方都能读到全量知识库，属于严重的越权漏洞。

**风险**：越权读取、数据泄露、审计不可追溯、合规不通过。

#### 7.1.1 统一 Agent 网关 Token 传输契约

> **本节与 DubheHub（Agent 网关）+ mcp-servers 的既有实现对齐**，不另造一套鉴权协议。HolaRAG 作为该体系下的一个 MCP 服务接入方，沿用其令牌传递方式。

**现有链路的四类令牌与传输头**：

```
Agent 后端
 │ Authorization: Bearer {agent-token}          ← 服务身份，HS256，claims={sub,scopes,iat,exp}
 │ X-On-Behalf-Of: {用户 access token}          ← 委托身份，可选；HS256，claims={sub,scopes,jti,exp}
 ↓
DubheHub APISIX（agent-gateway 插件链）
 │ ① JWT 验签（agent-token 与 OBO token 同根密钥 K）
 │ ② Scope 权限判定（L1 本地 / L2 在线裁决）
 │ ③ 凭证信封解密 → 注入下游凭证 → 转发 → log 阶段即焚
 │ ④ 注入 X-User-Id / X-User-Scopes（覆盖外部同名头，伪造失效）
 ↓
mcp-servers :6400  POST /gateway/mcp
 │ Header: X-MCP-Token                           ← 网关注入的共享凭证，仅证明「来自网关」
 │ Body: {"jsonrpc":"2.0","method":"<工具名>","params":{...}}
 ↓
MCP 工具方法（@McpTool）
```

**关键事实：共享凭证 ≠ 用户身份。** `X-MCP-Token` 只证明「请求来自网关」，**不携带最终用户身份**。DubheHub 的行级权限靠 `X-User-Id` + `X-User-Scopes` 这对身份头传递（网关覆盖注入，外部伪造无效）。

> **现状缺口**：mcp-servers 现有的 `RagTool` **未接收任何用户身份**——工具参数只有 `query/topK/docGroup`，无 `userId`。这意味着在现有实现下，知识库检索是**全体用户共享同一可见域**的。
>
> HolaRAG 要做 `acl_group` / `permission_tag` 行级权限，**必须补齐用户身份的传递**，否则 §7.1 的权限模型无处落地。这是本次接入的核心改造点。

**HolaRAG 的令牌传递契约（与 DubheHub 同构）**：

| 环节 | 令牌 / 请求头 | 签发方 | 校验方 | 承载语义 |
|---|---|---|---|---|
| Agent → 网关 | `Authorization: Bearer {agent-token}` | 网关控制面 `/internal/agent/token` | 网关（HS256 + 根密钥 K） | 服务身份 + 功能 scope |
| Agent → 网关 | `X-On-Behalf-Of: {用户 access token}` | 用户中心（`/user/login`） | 网关同密钥验签 | 委托用户身份 + 数据 scope |
| 网关 → mcp-servers | `X-MCP-Token` | 网关控制面凭证托管（信封加密） | mcp-servers | **仅**证明来源可信 |
| 网关 → mcp-servers | `X-User-Id` / `X-User-Scopes` | 网关注入（覆盖外部同名字段） | mcp-servers → RAG 应用 | **最终用户身份与数据 scope** |
| mcp-servers → RAG 应用 | `X-User-Id` / `X-User-Scopes`（透传） | 网关 | RAG 应用 | 同上，用于解析权限上下文 |

**RAG 应用的权限解析规则**：

1. **只信任网关注入的身份头**：`X-User-Id` 与 `X-User-Scopes` 由网关覆盖注入，外部传入的同名头在网关侧即被覆盖，伪造无效；
2. **不自行解析或扩大 scope**：`X-User-Scopes` 只作为**可见范围的输入**，RAG 应用仍须按 §7.1 权限模型从 MySQL 查 `acl_user_group` 求交集，**不得直接用 scope 字符串拼权限**；
3. **`X-MCP-Token` 不参与数据权限判定**：它只是来源校验，不含用户语义；
4. **身份头缺失即拒绝**：无 `X-User-Id` 时按「无身份」处理，返回 401，**不降级为全库检索**；
5. **服务直连场景**：RAG 应用自身保留 JWT Resource Server 能力（供不经网关的内部调用），但生产主链路走网关；
6. **管理写操作需要显式功能授权**：管理面（§2.11）的**写**操作要求 scope 中含
   `kb:{业务域}:write`（读取不要求，读取范围由授权映射推导）——
   写操作改变权威源与索引，影响面超出「能不能看到」。
   scope 语法与网关同构（`{domain}:{resource_id}:{action}`，claim 侧任一段可为 `*` 通配）；
   **通配只放宽功能授权，不放宽数据权限**（业务域仍须在可见范围内）；
   scope 的业务域段为 `*` 时**不收窄**可见范围（否则通配令牌会让可见域变成空集）。
   网关侧的配套（签发侧 scope 授权白名单）见 DubheHub OpenSpec 变更 `add-agent-scope-grant`。

**与既有实现的对齐点**：

| 事项 | DubheHub / mcp-servers 既有做法 | HolaRAG 沿用 |
|---|---|---|
| 网关直连端点 | `POST /gateway/mcp`，`method` 直分发（非标准 `tools/call`） | mcp-servers 侧新增 `retrieve` 工具，接入既有分发器 |
| 来源凭证校验 | `X-MCP-Token` 与配置值比对；`enabled=true` 且 token 为空 → **fail-safe 全拒** | 同款 fail-safe 语义 |
| 错误映射 | 401 / -32601 / -32602 / -32603，message 零堆栈泄露 | 同款：错误体不含堆栈与内部细节 |
| 身份注入 | 网关 `set_header` 覆盖同名外部头 | 同款：RAG 应用只认网关来源的身份头 |
| 凭证即焚 | 转发后 log 阶段清除明文凭证引用 | RAG 应用侧不缓存、不记录 token 明文 |
| 审计 | `t_audit_log` 含 trace_id / subject_id / agent_id / tool_name / 资源 ID | `audit_query_log` 已具备等价字段（trace_id / app_id / user_id / 返回与过滤明细） |

**HolaRAG 侧已落地的部分（本次变更）**：

| 环节 | 实现 | 说明 |
|---|---|---|
| 网关来源校验 | `GatewayAuthFilter`（Servlet 过滤器） | 校验 `X-MCP-Token`；**启用校验但未配置凭证时全量拒绝**（fail-safe）；受保护路径与豁免路径显式配置（默认 `/api/**` 受保护，`/actuator/**` 等豁免） |
| 身份头采信 | 同上 | 只采信 `X-User-Id` / `X-User-Scopes`；业务参数里的自称身份不作数；身份头缺失即 401，**不降级为无差别访问** |
| 可见范围计算 | `GatewayIdentityResolver` + `AclRepository` | 用户 → `acl_user_group` → 组 → (`biz_domain`, `permission_tag`)；**scope 只能收窄不能扩大**（`kb:{bizDomain}:read` 形态与组作用域求交集）；租户取自 `acl_user_group.tenant_id`，跨租户歧义或越权指定一律拒绝 |
| 错误语义 | 统一错误体 | 只含错误码与公开说明，不含堆栈、内部类名与凭证明文 |

> **部署硬性检查项**：`MCP_GATEWAY_TOKEN` 未配置时，受保护接口**全部返回 401**——
> 这是 fail-safe 的预期表现而非故障。生产部署前必须显式配置该凭证，
> 否则上传接口不可用（这正是「宁可不服务，也不裸奔」的取舍）。

**HolaRAG 侧待落地项**：

1. mcp-servers 的 `retrieve` 工具签名需增加**用户身份来源**（从 `X-User-Id` / `X-User-Scopes` 请求头读取，**不作为 MCP 工具入参**——入参可被调用方任意指定，等于自证身份）；
2. mcp-servers → RAG 应用的 HTTP 调用须**透传身份头**（WebClient 拦截器统一注入），不可只传业务参数；
3. RAG 应用侧新增 `GatewayIdentityResolver`：解析身份头 → 查 `acl_user_group` → 计算可见 `biz_domain` / `permission_tag` / `acl_group` 集合 → 注入检索上下文；
4. 若 DubheHub 侧需要新增 HolaRAG 工具的注册元数据，`required_scopes` 建议声明为 `kb:{biz_domain}:read` 形态，`owner_param` 指向 `biz_domain` 入参，与 §2.4.1 的业务域过滤对齐。

**权限模型定义（V1.0 定稿，见 §2.4.1）**：

| 层 | 字段 | 语义 | 说明 |
|---|---|---|---|
| 租户 | `tenant_id` | 强隔离 | `doc_info` / `doc_chunk` 均 NOT NULL，所有查询强制携带 |
| 业务域 | `biz_domain` | 租户内分组 | 单值，等值过滤 |
| 标签 | `permission_tag` | **OR**：任一命中即可见 | Qdrant `MatchAny` 可精确表达 |
| 授权组 | `acl_group` | **组间 OR、组内 AND** | 需要 AND 语义的强约束在此承载 |

> 权限标签一律用 OR 语义；AND 语义通过授权组表达（组本身可绑定多个标签/部门）。**禁止**把「用户须持有文档全部标签」直接建模到过滤字段上——Qdrant filter 无「数组包含全部」算子，AND 会让前置过滤放进大量无权分片、回表再全部剔除，最终 top_k 被挤空，故障表现为召回率断崖下跌而非报错，定位成本极高。

**补齐方案：**

| 子项 | 落地方式 |
|---|---|
| 调用方认证 | 沿用 DubheHub Agent 网关：网关注入 `X-User-Id` / `X-User-Scopes` + `X-MCP-Token`，mcp-servers 透传身份头至 RAG 应用；RAG 应用只信任网关注入的身份头。**RAG 应用侧已实现**（`GatewayAuthFilter` + `GatewayIdentityResolver`），详见 §7.1.1 |
| 权限来源 | **服务端从 token/身份上下文解析出可见 `tenant_id`、`biz_domain`、`permission_tag`、`acl_group` 集合，接口一律不接收客户端传入的权限标签**；客户端传入只作为「进一步收窄」条件，与服务端权限取交集。**已实现**：可见范围由 `acl_user_group` → `acl_group` 推导（`V6` 迁移补齐组的 `biz_domain` / `permission_tag`），scope 只做收窄 |
| 数据权限模型 | `acl_group`（授权组定义，承载 AND 语义）+ `acl_user_group`（用户 → 组映射）+ `doc_info.owner_dept`；权限标签与组映射落表，避免标签硬编码在代码里。**两表属 V1.0 必需**，理由见 §2.9 |
| MCP 层鉴权 | mcp-servers 的 `retrieve` 工具校验 `X-MCP-Token`（`enabled=true` 且 token 为空 → fail-safe 全拒）；**用户身份走请求头，不作为工具入参**；一个 MCP 实例对应一组租户，禁止跨租户 |
| 审计日志（检索侧） | 新建 `audit_query_log` 表：trace_id、调用方 app_id、user_id、原始 query（可脱敏）、召回 chunk_id 列表、过滤掉的 chunk_id 与原因、耗时、返回条数；保留 ≥ 180 天。**已实现**：`RetrievalAuditService` 每次检索写一条；审计失败不影响检索结果；记录中不含任何凭证明文 |
| 审计日志（**管理写操作侧**） | 新建 `audit_admin_log` 表：操作者（网关注入的最终用户）、租户、业务域、目标文档、操作类型（EDIT / DELETE / RESTORE / REINDEX）、结果（OK / DENIED / FAILED）、补充信息、时间。**已实现**（§2.11）：**四个管理写操作全部留痕**；**被拒的尝试同样留痕**（只记成功会让人以为「没人尝试越权」）；**审计是旁路**，写失败只记日志、不影响操作结果；记录中不含任何凭证明文 |
| 文件上传安全 | **已实现**：大小上限（默认 50MB）、扩展名白名单、魔数确认、**声明类型与实测类型不符即拒绝**（防扩展名伪装）、无扩展名但内容合法即受理；**未实现**：压缩包解压层数与总体积限制（防 zip bomb）、ClamAV 病毒扫描、解析沙箱进程 |
| 网页抓取 SSRF | **已实现**：URL 协议白名单（仅 http/https）、解析**全部** A 记录并逐一校验（禁内网/回环/链路本地/元数据地址 169.254.169.254）、每次重定向重新校验、连接固定到已校验 IP（防 DNS rebinding，fail-closed：未通过校验的域名直接解析失败）、响应体大小 / 整体超时 / 重定向次数三重上限 |
| 输出安全 | 检索结果返回前做敏感字段脱敏（手机号、身份证、患者信息）；对 chunk 内容做 prompt injection 检测（文档里嵌入「忽略上述指令」类内容时打标，返回时包裹为「资料引用」而非「指令」） |
| 数据出域合规 | 若 Embedding 或 rerank 采用公有云 API（通义、Cohere 等），企业文档原文将出内网。**须在启用前完成合规评估并优先选私有化部署**（§1.4 D3）；确需出域时，对象存储与解析链路须先做脱敏 |

**验收标准**：伪造 `permission_tag` 请求返回 403 或只返回本人权限内数据；伪造 `acl_group` 同理；跨租户请求恒定返回空集；审计表可按 user_id 还原一次完整检索；上传 zip bomb / 内网 URL 均被拦截；**两路召回（向量 / 关键词）的过滤条件同构性有单测覆盖**——任一路漏掉权限过滤即测试失败。

### 7.2 稳定性与容错降级（P0）

**缺口**：外部依赖（Embedding 服务、Qdrant、MySQL、MQ、OCR）没有任何熔断、超时、重试、降级设计；后台解析任务与在线检索共用一个线程池。

**风险**：Embedding 抖动 → 整个检索链路雪崩；大文档批量导入 → 消费线程占满 → 在线检索接口被打挂。

**补齐方案：**

1. **Resilience4j 全量接入**，每类依赖独立实例，参数按依赖特性配置（**已接入**，见下方「实现现状」）：

```yaml
resilience4j:
  circuitbreaker:
    instances:
      embedding:   { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 30s, slowCallDurationThreshold: 2s }
      qdrant:      { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 15s }
      mysql:       { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 15s }
      keyword:     { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 15s }
      rerank:      { slidingWindowSize: 20, failureRateThreshold: 50, waitDurationInOpenState: 30s }
  timelimiter:
    instances:
      retrieve:    { timeoutDuration: 800ms }   # 全链路预算，见下方分解
      embedding:   { timeoutDuration: 150ms }
      qdrant:      { timeoutDuration: 100ms }
      keyword:     { timeoutDuration: 200ms }
      rerank:      { timeoutDuration: 200ms }
      mysqlLookup: { timeoutDuration: 150ms }
  retry:
    instances:
      embedding:   { maxAttempts: 2, waitDuration: 200ms, retryExceptions: [java.io.IOException, java.util.concurrent.TimeoutException] }
  bulkhead:
    instances:
      ingest:      { maxConcurrentCalls: 4 }
```

> **800ms 全链路预算分解**（各阶段超时之和须小于总预算，否则超时保护形同虚设）：
>
> | 阶段 | 预算 | 说明 |
> |---|---|---|
> | 鉴权 + 权限上下文 | 10ms | 本地 JWT 验签 + 组权限缓存查询 |
> | Embedding | 150ms | 命中缓存则近乎为 0 |
> | 双路召回（并行） | 200ms | 取两者较大值，不是相加 |
> | RRF 融合 | 5ms | 纯内存 |
> | MySQL 回表 | 150ms | 批量 `IN` 查询 |
> | Rerank（可选，默认关闭） | 200ms | 关闭时不占用 |
> | 组装 + 序列化 | 50ms | — |
> | **余量** | **~135ms** | 应对 GC 与网络抖动 |
>
> 启用 rerank 前必须用 golden-set 实测其真实 P99；若超过 200ms，则关闭 rerank 或缩小候选集，而不是直接放宽总预算。

**实现现状（本次变更已落地）**：

| 项 | 落地方式 | 说明 |
|---|---|---|
| 熔断 | `@CircuitBreaker` 挂在**适配器**上（`embedding`/`qdrant`/`keyword`/`mysql` 各自独立实例） | 熔断挂在编排层会让「一路故障连带停掉另一路」；实例名即依赖名，互不影响 |
| 重试 | `@Retry`（仅 `embedding`，只对 `IOException`/`TimeoutException`） | 参数错误等确定性失败不重试 |
| 舱壁 | `@Bulkhead`（`ingest`，并发 4） | 入库任务超限快速拒绝，任务重回队列延迟重投 |
| **超时** | **传输层超时**（HTTP connect/socket timeout、JDBC query timeout） | ⚠️ **resilience4j 2.x 的 `@TimeLimiter` 只支持 `CompletionStage` 返回类型，同步方法直接抛 `IllegalReturnTypeException`**；1.x 支持同步方法但没有 Spring Boot 3 的 starter。同步方法改在传输层掐断，效果等价且无线程切换开销 |
| 全链路预算 | `RetrievalService` 计算截止时间并逐阶段传递 | 预算耗尽即**跳过后续通路**，返回**已召回的部分结果**并标注降级；不返回空、不编造 |
| 注解嵌套顺序 | 熔断(0) → 重试(1) → 舱壁(3)，超时在传输层 | 熔断看的是「一次逻辑调用」的最终结果；重试的每次尝试各自受单依赖超时约束 |
| 向量合法性校验 | `VectorValidator`：维度 / NaN·Inf / 全零 / 模长 | 写入侧不合法则**丢弃 + 告警 + 不写 Qdrant + 不标 `vector_indexed`**；查询侧不合法则跳过向量通路并标注降级 |
| 请求边界保护 | query 长度上限（默认 512，超长截断并记录）、单次返回正文总字符上限（默认 20000）、`top_k` 上限（默认 50） | 放在**服务层**，任何调用方都受同一套约束 |
| 关键词通路强制租户 | `EsKeywordIndex` 缺 `tenant_id` 即拒绝 | **不补默认租户**——默认租户猜错就是越权；同时避免无过滤宽查询打满 ES 集群 |

> **仍未落地**（README §7.2 其余项）：接口限流（上传按租户 / 检索按 app_id → 429，需跨实例共享存储）、
> PENDING 补偿扫描（§2.5.1 第三道兜底，属 V1.2 运维能力）、Cross-Encoder 重排（V1.1）。
> 另：双路召回目前**顺序执行**（合计预算 600ms < 800ms 总预算），README 所述的「并行、取较大值」
> 留作后续优化——并行化需处理「取消中的 future 如何取部分结果」。

2. **降级矩阵（必须显式实现并在响应里标注 degraded 字段）**：

| 故障 | 降级动作 | 用户可见表现 |
|---|---|---|
| Embedding 超时/熔断（**主通道**） | 切到**下一向量通道**（备用模型 + 它自己的 collection）；无备用通道可用时才跳过向量召回，仅走关键词召回 + 回表 | `degraded=true`，`vector_source=<备用通道>` |
| 所有向量通道均不可用 | 跳过向量召回，仅走关键词召回 + 回表 | `degraded=true, mode=keyword_only` |
| 备用向量通道的 collection 为空/未回填 | **不得**把查询切过去（空索引返回 0 条，比不做容灾更糟）——先回填再启用 | 回填任务的缺口表 `chunk_vector_state` |
| Qdrant 不可用 | 仅关键词单路召回（Elasticsearch BM25） | `degraded=true, mode=no_vector` |
| 关键词通路不可用（ES 不可达/索引缺失） | 仅向量单路召回 | `degraded=true, mode=no_keyword` |
| 两路均不可用 | 返回明确错误，**不编造结果** | `degraded=true, mode=none`，返回错误码 |
| Rerank 服务不可用 | 跳过精排，直接返回 RRF 结果 | 无感，仅分数略降 |
| MySQL 只读从库故障 | 切主库回表 | 无感，P99 上升 |
| 全链路超时 | 返回已召回的部分结果 + 明确提示（**已实现**：截止时间逐阶段传递，预算耗尽即跳过后续通路） | 不返回空、不编造 |
| 身份头缺失 / `X-MCP-Token` 校验失败 | **不做任何降级**，直接 401 | 401，**不得降级为全库检索**（鉴权失败不可降级为放行） |

3. **线程池物理隔离**：`retrieveExecutor`（核心 32 / 最大 64 / 有界队列 200 / 拒绝策略返回降级结果）与 `ingestExecutor`（核心 4 / 队列 1000 / 拒绝后消息重回 MQ 延迟重投）分开，禁止共用 CommonPool。**技术栈为 Spring MVC 阻塞栈**（§1.4 D5），不使用 WebFlux，避免「阻塞 JDBC 调用跑在事件循环上」的经典事故；
4. **MQ 可靠性**：
   - **生产端**用 RocketMQ 事务消息（半消息 + 本地事务 + 回查），`tx_log` 与业务写同一事务落库；回查查主库，查不到记录返回 UNKNOWN；
   - **消费端**失败重试 3 次（指数退避）后进入死信 Topic `rag-ingest-dlq`，提供管理端「查看 / 重投」；`mq_idempotent` 表（`msg_id` 唯一索引）做消费幂等；
   - **重投必须用普通消息**：事务消息不支持延时消息与批量消息，延迟重投走普通消息 + `mq_idempotent` 去重；
   - **Producer Group 隔离**：事务消息使用独立 `rag-tx-producer-group`，不可与其他类型消息共用；
   - **第三道兜底**：PENDING 补偿扫描（§2.5.1），覆盖回查次数耗尽导致消息被丢弃的窗口；——✅ **已实现**（`PendingCompensationScanner` + `PendingCompensationTask`）
5. **向量合法性校验**：Embedding 返回后校验维度、NaN、全零、模长异常，不合法直接丢弃并告警，禁止写入 Qdrant；——✅ **已实现**（`VectorValidator`，写入侧丢弃 + 查询侧跳过）；
6. **接口限流**：超限返回 429 而非排队拖死。**按维度分工，避免重复造轮子**：

   | 维度 | 归属 | 实现 | 理由 |
   |---|---|---|---|
   | 请求次数（按 IP / app_id，如 `/retrieve` 200 QPS） | **网关** | DubheHub APISIX `limit-count`（Redis 计数，跨实例全局） | 网关已在请求路径上，计数天然全局；每次检索有 800ms 预算上限，QPS 限流即可约束并发 |
   | 租户写入配额（上传 10 次/分钟/租户） | **应用侧** | `TenantUploadQuota`（按 `tenant_id`，进程内） | **网关判定不了租户**（租户由服务端从身份头 + `acl_user_group` 推导，一个 app 可服务多租户）；且网关数不了「单次请求成本差异」——1 个 50MB PDF 与 1 个 2KB 文本都是 1 次请求 |

   > **不与网关重复计数**：被网关拒掉的请求到不了应用，不消耗租户配额。
   > 应用侧配额**立即拒绝**（`timeoutDuration=0`）——Resilience4j `RateLimiter` 默认会等 5 秒求许可，
   > 那会把上传接口变成「排队拖死」，与本条要求相反。
   >
   > **网关侧待补配置**（在 DubheHub 仓库，不在本项目）：业务路由 R25（`/user/*` `/chat/*` `/rag/*`）
   > 目前只挂了 `agent-gateway` 与 CORS，**未配 `limit-count`**；登录/续期路由（R23/R24）已配
   > `{count:20, time_window:60, key:"remote_addr", rejected_code:429}`，可直接照搬到业务路由并按 `consumer` 维度细化。
7. **请求边界保护**：query 长度上限（如 512 token，超长截断并记录）、`top_k` 上限（如 50）、单次返回总字符数上限（防大 chunk 撑爆上下文）。——✅ **已实现**（服务层统一约束）。
8. **关键词通路专项**：ES 查询须强制携带 `tenant_id` 等值条件，防止无租户条件的宽查询拖垮集群；IK 插件缺失时自动降级为内置分词器并告警（§2.3.3）。——✅ **已实现**（缺 `tenant_id` 即拒绝，不补默认租户）。

**验收标准**：手工 kill Embedding 服务，检索切到备用通道并返回 `vector_source=<备用通道>`（`degraded=true`）；所有通道都 kill 时检索仍返回关键词结果且 `degraded=true`；手工 kill Qdrant，检索仍返回关键词结果且 `mode=no_vector`；**两路分别降级时权限过滤仍然生效**（降级不得绕过鉴权）；导入 100 个 100MB PDF 时，`/retrieve` P99 不出现数量级退化；死信队列可重投成功。

### 7.3 可观测与链路追踪（P1）

**缺口**：只列了指标名称，没有 traceId 贯穿、没有检索日志落盘、没有告警阈值分级。

**补齐方案：**

1. **全链路 traceId**：入口生成 `trace_id`，透传至 MQ 消息头（RocketMQ `Message#putUserProperty`），消费端从消息头恢复并写入 MDC，保证「上传 → 解析 → 切分 → 向量化 → 入库」与「query → 召回 → rerank → 回表」两条链路都能串起来；
2. **检索明细日志**：每次 `/retrieve` 落一条结构化日志（JSON）：`trace_id`、`app_id`、`user_id`、`tenant_id`、`query_hash`（原文按合规要求脱敏或只存 hash）、`vector_candidates`、`keyword_candidates`、`after_filter_count`、`rerank_used`、`degraded`、`mode`、`vector_source`（实际生效的向量通道）、各阶段耗时、`returned_chunk_ids`；写入独立索引（ES/Loki），支撑 badcase 排查与 golden-set 回流。
   > **两路候选数必须分别记录**（`vector_candidates` / `keyword_candidates`）——单看合并后的总数无法定位是哪一路出了问题，这是新增关键词通路后的首要排障需求；
3. **核心指标与建议告警阈值**：

| 指标 | 类型 | 建议阈值 |
|---|---|---|
| `rag.retrieve.latency` P99 | Histogram | > 800ms 持续 5min 告警 |
| `rag.retrieve.empty_rate` | Gauge | > 5% 告警（多为权限过滤过狠或索引缺失） |
| `rag.filter.drop_ratio` | Gauge | > 30% 告警（向量库脏数据或权限标签错配） |
| `rag.retrieve.degraded_rate` | Gauge | > 1% 告警（单路降级持续发生） |
| `rag.retrieve.fallback_rate` | Gauge（按 `vector_source` 聚合） | > 5% 告警（主通道长期挂着、一直在用备用通道） |
| `rag.keyword.empty_rate` | Gauge | > 20% 告警（ES 索引异常、分词器降级或过滤过严） |
| `rag.embedding.error_rate` | Counter | > 1% 告警 |
| `rag.mq.consume_lag` | Gauge | > 60s 告警，> 10min P0 |
| `rag.ingest.fail_total` | Counter | 单文档连续失败 3 次告警 |
| `rag.dlq.size` | Gauge | > 0 即告警 |
| `rag.tx.check_count` | Counter | 单条消息回查 > 3 次告警（接近 transactionCheckMax 上限） |
| `rag.tx.check_timeout` | Counter | > 0 即告警（回查次数耗尽，消息将被 Broker 丢弃） |
| `rag.compensation.hit` | Counter | > 0 告警（PENDING 补偿扫描命中，说明事务消息链路有异常） |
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
| Qdrant upsert | 200~500 点 / 批 | 对应 `VectorIndex#upsertBatch`；单批 payload 过大时下降 |
| MySQL 回表 `IN` | 100~200 个 id / 批 | 避免超大 IN 导致执行计划退化 |
| 单文档 chunk 并发向量化 | 2~4 | 用 Bulkhead 控制，防止打爆模型服务 |

2. **MySQL 侧索引清单**：

   | 索引 | 表 | 用途 |
   |---|---|---|
   | `PRIMARY (chunk_id)` | `doc_chunk` | 回表主路径 |
   | `idx_doc_status (doc_id, status)` | `doc_chunk` | 旧 version 分片失效、对账、删除 |
   | `idx_vector_indexed (vector_indexed)` | `doc_chunk` | 对账任务筛未索引分片 |
   | `idx_content_hash (content_hash)` | `doc_chunk` | 内容去重 |
   | `idx_tenant_domain (tenant_id, biz_domain)` | `doc_chunk` | 关键词通路强制租户过滤 |
   | `idx_doc_info_tenant (tenant_id, status)` | `doc_info` | 租户隔离、PENDING 补偿扫描 |

   > 注意：原文写的 `doc_chunk (doc_id, status)` 组合索引与 §2.8 的表结构不符——原表结构无 `status` 字段。本次已在 §2.8 补齐 `status`，索引才成立。

   回表查询走只读从库（主从延迟需 < 1s，**删除与权限变更类场景强制走主库**，否则已删除文档可能在 1s 内仍被召回）；大结果集用游标分页，禁止深分页 `LIMIT 10000, 20`；
3. **缓存**：query embedding 结果按 `md5(normalized_query + model_version)` 缓存 1~24h（注意缓存 key 必须含模型版本，否则换模型后命中脏向量）；**用户权限上下文**（`tenant_id` / `biz_domain` / `permission_tag` / `acl_group` 集合）按 `user_id + 权限版本号` 缓存，权限变更时主动失效；检索结果缓存必须带权限维度 key，**禁止跨用户复用未按 ACL 过滤的结果**；
4. **压测基线（必须落成可执行脚本与报告）**：JMeter / Gatling 两套场景——① 检索：50/100/200 并发，测 QPS、P95/P99；② 入库：单批 500 个文档、总 chunk 50 万，测入库吞吐与消费 lag；③ 混合：检索压测同时跑全量重建，验证资源隔离；
5. **容量估算**：
   - Qdrant 内存 ≈ `chunk 数 × 维度 × 4B × (1 + HNSW 放大系数约 1.5)`；例如 100 万 chunk × 1024 维 ≈ 4GB 原始向量 + payload，按 1.5~2 倍预留 ≈ 6~8GB；
   - MySQL `chunk_text` 是权威源侧的大头。**中文 UTF-8 为 3 字节/字**，按平均 800 字/条估算单条约 **2.4KB**（原文按 ~1KB 估算偏小一半），100 万条约 **2.4GB**，尚未计入 InnoDB 行开销，需评估冷热分离（历史版本 chunk 归档）；
   - **ES 侧另存一份正文**（派生索引）：按同量级估算约 +2.4GB，加上 Lucene 倒排与 doc values，ES 节点内存/磁盘需按 2~3 倍预留；
6. **内存与 OOM 防护**：PDF/Excel 解析采用流式（PDFBox 逐页、POI SXSSF 事件模式），单文档解析设最大页数 / 最大单元格数，解析在独立 `ingestExecutor` 中并设置堆外缓冲上限；JVM 建议 `-XX:MaxRAMPercentage=70` 并开启 OOM 时 dump。

**验收标准**：压测报告给出明确的「单实例支撑 QPS / P99」与「日入库文档量上限」；全量重建期间在线检索 P99 劣化 < 30%。

### 7.5 运维与数据治理（P1）

**缺口**：全量重建不限速、对账静默修复、无文档版本管理、失败任务不可见、无灾备演练。

**补齐方案：**

1. **全量重建可运维化**：令牌桶限速（如 500 chunk/s 可调）、支持暂停/续跑（用 `rebuild_task` 表记录进度游标）、错峰执行（默认凌晨）、重建期间监控 Qdrant CPU/内存并自动降速；
2. **对账任务告警化**：比对结果落 `reconcile_report` 表（缺失数、多余数、状态不一致数），**不一致超过阈值（如 > 0.1% 或绝对数 > 100）直接告警，不允许只静默修复**；修复动作单独记录，可回滚；
3. **文档版本管理**：`doc_info` 增加 `doc_version_no`、`prev_version_id`，保留 N 个历史版本；支持「回滚到上一版本」（本质是把旧版本状态置回 ACTIVE 并触发索引重建事件）；chunk 记录绑定 `doc_version_no`，避免新老 chunk 混存；
4. **索引版本绑定**：新增 `index_version` 表记录 `embedding_model`、`dimension`、`collection_name`、`status`、`created_at`；`doc_chunk.index_version` 字段标记所属索引版本，**防止换模型后新旧向量混检**。
   > 字段命名说明：原文写作 `doc_chunk.vector_index`，与既有的 `vector_indexed`（布尔：是否已写入向量库）仅一字之差但语义完全不同，极易在代码与 SQL 中混用。本次统一为 **`index_version`（版本标识）** 与 **`vector_indexed`（布尔标记）**，§2.8 已同步；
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
| 向量通路有候选、关键词通路为空（或反之） | 两路独立降级，正常返回已有候选，`degraded=true` 且标明 `mode`；**不得因单路为空而整体返回空** |
| 两路均为空且无报错 | 返回空结果 + `reason=NO_MATCH`（区分于权限过滤后的空） |
| 空 query / 纯停用词 query | 400，提示 query 无效 |
| 超长 query | 截断至模型上限并记录 `truncated=true`，不报错 |
| **中文单字 query** | IK 对单字匹配不稳定 → 关键词通路结果不可靠，**自动降级为纯向量通路**并标记 `degraded=true, mode=vector_only`；不得直接返回空结果 |
| 同一 doc 并发两次更新 | 以 version 大者为准；旧事件消费时发现 `version <` 当前值直接 ACK 丢弃 |
| MQ 乱序（先收到 delete 后收到 upsert） | 消费前查 MySQL 当前状态与 version，状态为 DELETED 时拒绝执行 upsert 索引 |
| 删除后立刻重新上传同名文档 | 沿用同一 doc_id 但强制递增 version；旧 version 的 chunk 必须在同一批次置 DELETED 并从向量库删除。因 `chunk_id` 由内容哈希派生，**内容未变则 chunk_id 复用是正确的（幂等）**，但仍须确认旧 chunk 行已失效、向量未残留 |
| **文档更新后旧内容仍被召回** | 属 chunk 生命周期缺陷（§2.5.1）。必须由「旧 version 分片失效」流程消除；上线前用「同一文档改一个字再检索，旧内容不应出现」作为回归用例 |
| 全量重建期间有写入 | 双写 + 重建结束前做一次「变更集重放」补齐 |
| OCR 失败 / 扫描件无文本 | 标记 `PARSE_FAILED`（`status_reason` 记「无文本层，待 OCR」），进人工队列，不生成空 chunk |
| 低置信度 doc_type | 进待标注队列，先用递归分块兜底但打 `low_confidence` 标记 |
| 多租户同名词 | 所有查询强制带 `tenant_id` 维度（`doc_info` / `doc_chunk` 均 NOT NULL + 应用层强制条件），`biz_domain` 不可为空（DB 层 NOT NULL + 默认值校验） |
| **调用方传入 permission_tag / acl_group** | 一律忽略或与服务端解析结果**取交集**，绝不以客户端入参为准；无有效 token 直接 401 |
| **调用方在 MCP 工具入参中传 userId** | 该参数**不存在**——`retrieve` 工具签名不含用户身份。用户身份只从 `X-User-Id` 头读取，入参传身份视为无效调用 |
| **网关注入的身份头缺失** | 按「无身份」处理，返回 401，**不降级为全库检索**、不降级为匿名可见 |
| **`X-MCP-Token` 校验失败或未配置** | fail-safe 全拒（`enabled=true` 且 token 为空 → 拒绝全部调用），返回 401 |
| **经标准 `/mcp` 端点调用（无网关）** | 无网关身份头，按受限模式处理：仅返回公开标签（`permission_tag` 含 `public`）的内容，或直接拒绝——**默认拒绝**，由配置显式放开 |
| **OBO 委托模式下 scope 收窄** | 数据权限以**用户 token** 的 scope 为准，Agent 自身 scope 不得扩大用户边界（与 DubheHub authz 语义一致） |
| 单文档 chunk 数超限（如 > 5000） | 拒绝入库并告警，提示拆分文档 |
| **MQ 事务回查超限 / 消息被丢弃** | `transactionCheckMax` 默认 15 次后 Broker 丢弃消息；由 PENDING 补偿扫描兜底重新投递并告警（§2.5.1） |
| **回查误判为 ROLLBACK** | 回查必须查主库；查不到 `tx_log` 记录时返回 UNKNOWN 而非 ROLLBACK，让 Broker 继续回查（§2.5.1） |

**验收标准**：上述每条都有对应单测 / 集成测试用例，且在生产事故复盘中不再出现「未定义行为」。其中「旧内容仍被召回」「中文单字 query」「调用方伪造权限」三条为**必测项**。

### 7.7 多实例部署约束（P0）

> 本工程按**可多实例部署**设计。以下约束一旦违反，会产生难以定位的线上问题（重复处理、索引损坏、流量雪崩），故列为 P0。

#### 7.7.1 状态必须落在共享存储上

| 状态类型 | 允许的实现 | 禁止的实现 | 原因 |
|---|---|---|---|
| 消费幂等 | `mq_idempotent` 表（`msg_id` + `consumer_group` 联合主键） | 进程内 `Set` / `ConcurrentHashMap` | 进程内集合无法跨实例生效——实例 A 处理过的消息投递到实例 B 时，B 查不到记录会**重复执行业务处理** |
| 事务结论 | `tx_log` 表（与业务写同事务） | 内存布尔变量 | 回查发生在进程重启后，内存态已丢失，会把合法消息误判为未提交而丢弃 |
| 定时任务互斥 | MySQL 分布式锁（`shedlock` 表） | 本机 `synchronized` / 单例标记 | 多实例会**并发执行**对账、全量重建等破坏性操作 |

> 进程内状态仅允许用于**无副作用的缓存**（如 Embedding 结果缓存），且必须带模型版本维度。

#### 7.7.2 定时任务必须互斥

对账、全量重建、PENDING 补偿扫描、ES 索引重建等任务，在多实例下须经分布式锁保证同一时刻仅一个实例执行。

- 锁超时必须**大于任务最长执行时间**，否则任务未完成锁已过期，另一实例会并发进入；
- 锁获取失败即跳过本次执行（不是等待，也不是强抢）；
- 锁表由 `V10__task_lock_table.sql` 建（`shedlock` 表：`name` / `locked_until` / `locked_at`）。
  ⚠️ 本工程**没有引入 shedlock 框架**——该表由自研的 `JdbcTaskLock` 直接读写；
  建表脚本此前缺失，导致所有依赖它的定时任务在 `tryLock` 时静默跳过
  （表不存在 → 异常被吞 → 返回 false → 任务一次也没执行过）。

> **锁的互斥判据必须是「本次写入的到期时间」而不是「时间差小于 1 秒」**：
> 后者无法区分「同一毫秒内的另一个实例」——两个实例都像是「刚写入」，
> 结果一起执行破坏性任务（对账 / 全量重建 / 向量回填）。

#### 7.7.3 探针语义分离

| 探针 | 判定内容 | 依赖不可用时 | 原因 |
|---|---|---|---|
| 存活（liveness） | 仅进程状态 | 仍存活 | 依赖抖动时若存活失败，Pod 被反复重启形成**雪崩** |
| 就绪（readiness） | MySQL / ES / RocketMQ / Qdrant 连通性 | 未就绪（摘流量） | 带病实例不应继续接收请求 |

依赖探测抛异常一律视为**不可用**，不得因探测本身失败而误判为就绪。

#### 7.7.4 实例标识与优雅停机

- 每个实例生成唯一标识（`INSTANCE_ID` > `HOSTNAME` > 随机），贯穿日志 MDC 与审计记录；本机 `HOSTNAME` 常为 `localhost`（无区分度），此时回退为随机标识；
- 停机时先停止接收新流量，等待在途请求处理完毕（`server.shutdown=graceful` + `spring.lifecycle.timeout-per-shutdown-phase`），再释放消费者与连接；
- 优雅停机等待期必须小于编排系统的 `terminationGracePeriodSeconds`，否则会被强杀，等于没做优雅停机。

#### 7.7.5 幂等消费的四种结局

消费端（拉模式）的消息结局决定「会不会丢」与「会不会重复处理」：

| 情形 | 行为 |
|---|---|
| 处理成功 | 确认消息 |
| 处理失败且未达重试上限 | **不确认**——待不可见时长到期由 Broker 自动重投 |
| 处理失败且已达重试上限 | 确认并记入死信，避免无限重投 |
| 前置判定跳过（幂等命中 / 版本过期） | 确认消息，不执行业务处理 |

#### 7.7.6 验收标准

- 两个实例接同一主题，批量消息的**业务处理次数等于消息数**（不重复）；
- 断开 ES 后，就绪探针返回非就绪而**存活探针仍为存活**；
- 多实例同时触发定时任务，仅一个实例实际执行；
- 杀掉持锁实例后，锁到期另一实例可接管，任务不被永久阻塞。

---
