# Design

## Context

仓库当前只有 README（v1.2 架构文档）与 `src/main/resources/db/migration/` 下 4 个 DDL 脚本，**没有任何 Java 代码与 `pom.xml`**。因此本变更同时承担「从文档形态到工程形态」的落地职责，而不只是替换某个组件。

两个参考实现是本变更的技术锚点：

- **mcp-servers**（`/Users/jizuz/WorkSpace/JAVA/work/mcp-servers`）：Spring Boot 3.3.4 + Maven + RocketMQ 5.x gRPC 客户端，其 BM25 为**进程内实现**；
- **DubheHub**：Agent 网关，令牌传递契约已在 README §7.1.1 定稿，本变更不改动该部分。

已在本地 Maven 仓库（`~/.m2`）核实可离线获取的依赖：`rocketmq-client-java` 5.2.2 / 5.3.2、`rocketmq-spring-boot-starter` 2.3.1、`spring-boot-starter-parent` 2.6.1 / 3.2.5 / 3.3.4、`spring-ai-bom` 1.1.0-M3、spring-cloud-alibaba 2023.0.1.0。**Elasticsearch 客户端与 Spring AI Alibaba 未缓存，首次构建需联网。**

已用 `javap` 反编译核实 `rocketmq-client-java` 5.2.2 的 gRPC 客户端**同时支持**普通消息与事务消息，关键 API 为：

- `Producer.beginTransaction()` 返回 `Transaction`
- `Producer.send(Message, Transaction)` 返回 `SendReceipt`
- `Transaction.commit()` 与 `Transaction.rollback()`
- `ProducerBuilder.setTransactionChecker(TransactionChecker)`
- `TransactionChecker.check(MessageView)` 返回 `TransactionResolution`（枚举含 COMMIT / ROLLBACK / UNKNOWN）

这直接支撑了 README D6/D8「生产端用事务消息」的定稿——**消费端模型与生产端事务机制互不冲突**，二者可并存于同一客户端。

## Goals / Non-Goals

**Goals**

- 关键词召回由 ES BM25 承担，且与稠密向量通路保持**过滤条件同构**（README §2.4 的既有硬要求）；
- RocketMQ 接入方式与 mcp-servers 保持形态一致，降低同体系内的认知与维护成本；
- 工程可在多实例下正确运行：消息不重复处理、定时任务不并发执行、权限判定结果一致；
- 派生索引（ES、Qdrant）相对 MySQL 权威源始终可重建。

**Non-Goals**

- 不改动鉴权与令牌传递契约（README §7.1.1 已定稿）；
- 不改动分块策略、Embedding 模型选型、向量库选型（README §1.4 D3/D5 等已定稿）；
- 不实现跨 Agent 协作、业务会话管理——属 DubheHub 网关职责；
- 不在本变更内实现 RAG 核心的解析/切分/向量化全链路，只交付运行骨架与三条通路的基础设施能力。

## Decisions

### D1：ES 承接关键词召回，Qdrant 保持向量召回职责

ES 实现既有的 `KeywordIndex` 抽象，Qdrant 保持 `VectorIndex` 抽象，两者对称。

- **替代方案：ES 作为统一检索引擎（同时承担 BM25 与向量）** —— 否决。向量召回已由 Qdrant 承担且有 payload 前置过滤这一关键优势（README §1.3 约束 4）；若迁到 ES 需重做权限过滤与向量索引生命周期，收益不足。
- **替代方案：保留 MySQL FULLTEXT，ES 仅作备份** —— 否决。两套关键词索引意味着双份正文、双写放大与双份对账成本，且 MySQL FTS 的排序弱于真 BM25（README §2.3.3 已记录该限制）。
- **取舍**：多引入一个外部组件与一份正文副本。但正文副本**仅存在于派生索引**，MySQL 仍是唯一权威源，ES 可随时重建。

### D2：移除 MySQL FULLTEXT 索引，仅保留 ES 一份正文副本

新增迁移脚本 DROP `doc_chunk` 上的 FULLTEXT(ngram) 索引。

- **理由**：正文若在 MySQL 全文索引与 ES 中各存一份，写放大与存储成本翻倍；且两者的分词规则不一致会导致「MySQL 能查到、ES 查不到」或反之的困惑行为。
- **前提**：ES 必须可从 MySQL 全量重建（D1 已保证），因此移除 FULLTEXT 不损失可恢复性。
- **风险**：ES 不可用时关键词通路直接降级为纯向量（README §7.2 降级矩阵已定义 `mode=no_keyword`），召回质量下降但不丢功能。

### D3：ES 索引字段与 Qdrant payload 保持同构过滤维度

ES 文档的过滤字段与 Qdrant payload 一致：`tenant_id`、`biz_domain`、`permission_tag`（数组，OR 语义）、`acl_group`（数组，组间 OR）。

- **理由**：README §2.4.1 明确「两路召回的过滤条件必须同构——任一路漏掉权限过滤，都会让无权内容进入候选池并挤占 top_k 名额」。两套索引若字段语义不同，同构性无法保证。
- **落地约束**：ES 侧 `permission_tag` / `acl_group` 用 `terms` 查询（数组语义天然是「任一命中」，与 Qdrant `MatchAny` 一致），**不得使用会产生 AND 语义的查询**。

### D4：ES 索引以「权威源可重建」为设计前提

ES 索引不承载任何权威状态：分片正文、权限、状态一律以 MySQL 为准。ES 侧的分片有效性由同步链路保证（消费事件时写入/删除），对账任务比对两侧集合并修复。

- **理由**：延续 README §1.3「MySQL 是权威源」的核心原则。ES 若成为第二个真相源，权限判定将出现两套口径。

### D5：RocketMQ 消费端采用 SimpleConsumer 拉模式，与 mcp-servers 一致

采用 `SimpleConsumer` + 手动 `ack` + 不可见时长驱动重试 + 超限死信 + tag 表达式订阅，并以基类模板 + 生命周期启动器的形式组织（对齐 mcp-servers 的 `BaseConsumer` / `ConsumerStarter` 结构）。

- **替代方案：PushConsumer（`rocketmq-spring-boot-starter` 的 `@RocketMQMessageListener`）** —— 否决。代码量更少，但与 mcp-servers 的手写拉模式形态不一致，同体系内两套消费范式增加认知成本；且 starter 2.3.1 面向 remoting 客户端，与已选定的 gRPC 客户端不是同一套栈。
- **继续用拉模式的理由**：不可见时长驱动重试这一机制，在 gRPC 客户端下语义清晰且与 mcp-servers 生产验证过的行为一致。

### D6：生产端保留 RocketMQ 事务消息，与 mcp-servers 的普通消息不同

mcp-servers 用普通 `producer.send()` + 消息体 md5 与权威源比对来兜底乱序；HolaRAG 保留 README D6/D8 定稿的事务消息（半消息 + 本地事务 + 回查）。

- **理由**：事务消息把「本地事务是否提交」这一事实固化在 Broker 侧并可回查，而 md5 比对只能识别「内容是否变化」，无法区分「事务提交但消息未投递」与「事务未提交」。后者在 mcp-servers 中靠「权威源无记录即跳过」兜住，但代价是**消息已经发出去了**。
- **兼容性**：已核实 gRPC 客户端同时支持两者（见 Context），事务消息与拉模式消费端可并存。
- **代价**：事务消息不支持延时消息与批量消息（README §7.2 已记录），延迟重投须走普通消息。

### D7：消费幂等改用数据库表，废弃进程内集合

mcp-servers 的 `RagDocChangeConsumer` 用静态 `ConcurrentHashMap`（`HANDLED_MSG_IDS`）做 msg_id 去重，超过 10 万条即整体清空。

- **否决理由**：**该实现在多实例下不成立**——集合是进程内的，实例 A 处理过的消息被投递到实例 B 时，B 的集合中没有记录，会重复执行业务处理；容量超限清空更是把「已处理」判定退化为「最近处理过」。
- **选定方案**：复用 `init-mysql-schema` 已建的 `mq_idempotent` 表（`msg_id` + `consumer_group` 联合主键）。多实例共享同一张表，天然跨实例成立。
- **附带收益**：进程重启后幂等判定不丢失，而内存集合重启即清空。
- **代价**：每次消费多一次数据库写入。已由 README §7.4 批量参数与连接池覆盖评估。

### D8：ES 与 Qdrant 的写入同源于同一消费事件

分片向量写入 Qdrant 与分片文本写入 ES 由**同一次消费**触发，不设两条独立写入链路。

- **理由**：两索引若由不同链路写入，会出现「向量已可见但关键词不可见」的不一致窗口，而对账任务只能事后修复。同一事件驱动可保证两者同步可见。
- **约束**：ES 写入失败时，**不确认消息**（走重试），使向量与关键词索引最终一致。

### D9：定时任务用 MySQL 分布式锁互斥

对账、全量重建、PENDING 补偿扫描、ES 索引重建等定时任务，在多实例下需保证同一时刻仅一个实例执行。采用基于 MySQL 的分布式锁（ShedLock 或等价实现）。

- **替代方案：Redis 锁** —— 否决。引入 Redis 只是为了加锁，而 MySQL 已是必需依赖；用 MySQL 实现锁可少一个组件与一份运维面。
- **替代方案：Nacos 选主** —— 否决。配置中心的选主能力不足以表达「任务执行期持有锁」的语义，且任务锁需可跨实例正确释放。
- **注意**：锁持有时间需覆盖任务最长执行时间，否则任务未完成锁已释放 → 另一实例并发进入。

### D10：多模块 Maven 工程划分

工程按职责分模块：`common`（DTO/异常/工具）、`rag-core`（解析/切分/向量化/检索）、`rag-mq`（生产消费与事务消息）、`rag-web`（HTTP 接口与配置）。

- **替代方案：单模块** —— 否决。本变更一次性引入 ES、RocketMQ、MySQL、Qdrant 四类外部依赖，单模块会让「依赖边界」与「职责边界」混杂，后续拆分成本更高。
- **约束**：模块间依赖单向，禁止循环依赖。

### D11：依赖基线与 mcp-servers 对齐

`spring-boot-starter-parent` 3.3.4、Java 17、`rocketmq-client-java` 5.2.2、spring-cloud-alibaba 2023.0.1.0（Nacos 配置与注册）。

- **理由**：同体系内版本对齐可复用运维经验与本地 Maven 缓存，降低首次构建失败概率。
- **注意**：README 声明的 Spring AI Alibaba 与本变更的版本基线存在张力——Spring AI Alibaba 较新版本要求 Spring Boot 4.x，而本工程锁定 Spring Boot 3.3.x。**该张力需在实现阶段确认 Spring AI Alibaba 与 Spring Boot 3.3.x 兼容的版本线**；若无可用版本，则 Embedding 接入改用 Spring AI 原生 `EmbeddingModel` + 兼容端点（README §1.4 D3 的私有化部署本就不依赖 Spring AI Alibaba）。

### D12：ES 中文分词器与单字查询降级

中文分词优先使用 IK 分词器（`ik_max_word` 建索引 / `ik_smart` 查询）；若部署环境无法安装 IK 插件，降级为 ES 内置 `smartcn` 或标准分词器。

- **单字查询**：中文分词器对单字查询的匹配行为不稳定，应用层 SHALL 显式识别单字 query 并降级为纯向量通路，标注 `degraded=true, mode=vector_only`（对齐 README §7.6 已有约定）。
- **插件依赖风险**：IK 是第三方插件，部署时需保证 ES 镜像与插件版本匹配——列为部署前置检查项。

## Risks / Trade-offs

- **[ES 集群不可用导致关键词通路降级]** → 降级矩阵已定义 `mode=no_keyword`，检索不失败；同时保留「ES 全量重建」能力以缩短故障恢复时间；ES 需纳入就绪探针的关键依赖。
- **[ES 与 MySQL 正文副本不一致]** → ES 明确定位为派生索引；对账任务比对两侧 chunk_id 集合并自动修复；ES 索引可从 MySQL 全量重建，不丢数据。
- **[IK 插件缺失导致中文分词退化]** → 分词器可配置降级；部署前置检查项；分词质量纳入 golden-set 评测。
- **[多实例重复消费导致重复处理]** → 幂等改用数据库表（D7），跨实例成立；`mq_idempotent` 需定期清理但清理周期必须长于消息最大重投窗口。
- **[定时任务多实例并发导致索引损坏]** → 分布式锁互斥（D9）；全量重建这类破坏性操作须持锁执行且锁超时大于任务时长。
- **[首次构建需联网下载依赖]** → 本地 `~/.m2` 已缓存 RocketMQ 客户端、Spring Boot 3.3.4、Spring AI BOM、spring-cloud-alibaba；ES 客户端与 Spring AI Alibaba 需联网，构建前须确认网络可达。
- **[Spring AI Alibaba 与 Spring Boot 3.3.x 版本不兼容]** → D11 已记录；实现阶段优先验证，无法兼容时改用 Spring AI 原生 EmbeddingModel 抽象。
- **[两套检索索引增加运维复杂度]** → 接受该代价：ES 换来的真 BM25 相关性与多实例共享能力，是进程内 BM25 无法提供的；Qdrant 与 ES 均为可重建派生索引，MySQL 仍是唯一权威源。
- **[事务回查次数耗尽导致消息被丢弃]** → 沿用 README §7.2 既有结论：`transactionCheckMax` 默认 15 次后 Broker 丢弃半消息，由 PENDING 补偿扫描兜底，并新增 `rag.tx.check_count` / `rag.tx.check_timeout` 指标告警。

## Migration Plan

1. **阶段一 · 工程骨架**：建立 Maven 多模块工程、`pom.xml` 依赖基线、`application.yml`（含 Nacos 配置导入）、启动类、探针端点、优雅停机。
2. **阶段二 · 数据结构**：新增迁移脚本 DROP `doc_chunk` 的 FULLTEXT 索引；确认 `mq_idempotent` 表结构满足跨实例幂等（联合主键已满足）。
3. **阶段三 · 消息接入**：实现 MQ 基础层——事务消息 Producer（含 `TransactionChecker` 回查，读 `tx_log`）、SimpleConsumer 基类、生命周期启动器；消费幂等落 `mq_idempotent` 表。
4. **阶段四 · 关键词召回**：实现 ES 客户端封装、索引 mapping 与中文分词配置、`EsKeywordIndex`；接入双路召回与 RRF。
5. **阶段五 · 多实例加固**：定时任务接入分布式锁；实例标识贯穿日志与审计；就绪探针纳入 ES / RocketMQ / MySQL 连通性。
6. **阶段六 · 文档同步**：更新 README 的 D1 决策、§2.3.3 实现说明、§2.9 表清单、§5 迭代路径、§7.2 稳定性章节。

**回滚策略**：本变更为新增工程与新增组件，ES 通路可整体停用并降级为纯向量召回（README §7.2 降级矩阵已支持 `mode=no_vector`）。`doc_chunk` 的 FULLTEXT 索引移除不可逆，但可由迁移脚本重新加回。

## Open Questions

- Spring AI Alibaba 是否存在与 Spring Boot 3.3.x 兼容的版本线——若不存在，Embedding 接入改走 Spring AI 原生抽象（D11 已给出备选，不阻塞开工）。
- ES 集群的部署形态（单机 / 集群、是否复用现有基础设施）——影响 IK 插件的安装方式与索引别名策略，可在实现阶段确定，不影响本变更的模块划分与接口设计。
- `mq_idempotent` 的清理周期与消息最大重投窗口的具体取值——需在压测后标定，属运维参数而非设计决策。

## 与 init-mysql-schema 变更的衔接

`init-mysql-schema` 已完成但尚未归档，其能力尚未进入 `openspec/specs/`。本变更依赖它已建的 `tx_log`（事务回查依据）、`mq_idempotent`（跨实例幂等）、`doc_chunk`（正文与权限权威源）。归档时需注意：`init-mysql-schema` 的 `event-delivery-storage` 能力描述的是「Outbox → 事务消息」改造前的状态，归档前应确认其 `tx_log` 需求与本变更的 `mq-ingestion` 能力不重复定义。

