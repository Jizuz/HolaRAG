# Tasks

## 1. Maven 工程骨架（阶段一）

- [x] 1.1 创建根 `pom.xml`：声明 `spring-boot-starter-parent` 3.3.4、Java 17、模块 `common`/`rag-core`/`rag-mq`/`rag-web`、统一依赖管理（验证：`mvn -q validate` 通过且模块间依赖单向、无循环）
- [x] 1.2 各模块补齐 `pom.xml` 与包结构，`rag-web` 引入 `spring-boot-starter-web`、`spring-boot-starter-actuator`、`spring-boot-starter-jdbc`、`mysql-connector-j`、`flyway-core`、`rocketmq-client-java` 5.2.2、ES Java 客户端（验证：`mvn -q dependency:tree` 确认依赖解析成功）
- [x] 1.3 编写 `application.yml` 与 `application-dev.yml`：`spring.config.import` 走 Nacos（optional 前缀，不阻塞启动）、`rocketmq.proxy-endpoint`、`qdrant.rest-url`/`collection-name`/`embedding-dimension`、ES 连接与索引名、`mcp.gateway-auth` fail-safe 配置（验证：应用以 dev profile 启动成功并打印生效配置）
- [x] 1.4 实现启动类与优雅停机：注册 `ContextRefreshedEvent`/`ContextClosedEvent` 生命周期钩子，消费组件随上下文优雅关闭（验证：集成测试断言上下文关闭后消费者已释放且无残留线程）
- [x] 1.5 配置 Actuator 探针：存活探针仅查进程，就绪探针检查 MySQL / RocketMQ / ES / Qdrant 连通性（验证：断开 ES 后就绪探针返回非就绪，存活探针仍为存活）
- [x] 1.6 引入实例标识：生成实例 ID 并贯穿日志 MDC 与审计记录（验证：多实例日志可按实例 ID 区分）
- [x] 1.7 编写 `README` 工程说明段落：模块职责、本地启动步骤、依赖版本基线（验证：按 README 步骤可在本机完成一次构建与启动）

## 2. 数据结构调整（阶段二）

- [x] 2.1 新增迁移脚本 `V5__drop_mysql_fts.sql`：DROP `doc_chunk` 上的 FULLTEXT(ngram) 索引（验证：在 `hola_rag` 上执行成功，`SHOW INDEX FROM doc_chunk` 中 FULLTEXT 已消失，其余索引完好）
- [x] 2.2 核对 `mq_idempotent` 表满足跨实例幂等：`msg_id` + `consumer_group` 联合主键、保留期字段或清理脚本（验证：插入同一 `msg_id` 不同消费组均成功、同一组重复插入被拒）
- [x] 2.3 核对 `tx_log` 满足事务回查：按 `tx_id` 可查、状态可区分 COMMITTED/ROLLBACK（验证：回查等价查询返回预期行数，重复 `(aggregate_id, version, operation)` 被唯一键拒绝）

## 3. RocketMQ 接入（阶段三）

- [x] 3.1 实现事务消息 Producer：`beginTransaction()` → 发送半消息（keys 写 `tx_id`）→ 执行本地事务 → `commit()`/`rollback()`；本地事务与 `tx_log` 写入同一 MySQL 事务（验证：集成测试断言本地事务回滚时消息不可见、提交时可��）
- [x] 3.2 实现 `TransactionChecker`：按 `tx_id` 查**主库** `tx_log`，命中按状态判定、未命中返回 UNKNOWN（验证：回查未命中记录时返回 UNKNOWN 而非 ROLLBACK；主库延迟场景有单测覆盖）
- [x] 3.3 实现 SimpleConsumer 基类：手动 ack、不可见时长驱动重试、最大重试次数、超限进死信、tag 表达式订阅（验证：消费失败触发重投、重试超限后消息进入死信并可查询）
- [x] 3.4 实现生命周期启动器：上下文刷新时初始化全部消费者、上下文关闭时释放（验证：集成测试断言启动与关闭顺序正确且无 `IllegalStateException` 逃逸）
- [x] 3.5 消费幂等落 `mq_idempotent` 表，**不使用进程内集合**（验证：两个实例共享同一数据库，实例 A 处理过的消息投递到实例 B 时 B 跳过业务处理；集成测试覆盖）
- [x] 3.6 消费时按 `version` 判定过期事件并跳过（验证：投递低版本消息时索引无回写、消息被确认丢弃）

## 4. Elasticsearch 关键词召回（阶段四）

- [x] 4.1 封装 ES 客户端并配置索引 mapping：分片正文（IK 分词，建索引 `ik_max_word` / 查询 `ik_smart`）、过滤字段 `tenant_id`/`biz_domain`/`permission_tag`/`acl_group`（keyword）、`doc_id`/`version`（验证：集成测试断言写入后可按 keyword 精确过滤命中）
- [x] 4.2 实现 `EsKeywordIndex`：实现 `KeywordIndex` 抽象，查询用 `terms` 表达数组过滤（OR 语义），**不得使用产生 AND 语义的查询**（验证：单测断言 `permission_tag` 为任一命中即可召回，且与 Qdrant 通路过滤结果一致）
- [x] 4.3 实现分词器降级配置：IK 不可用时回退 `smartcn` 或标准分词器（验证：配置切换后查询仍可用且有告警日志）
- [x] 4.4 实现单字中文 query 的识别与降级：单字 query 走纯向量通路并标注 `degraded=true, mode=vector_only`（验证：单测断言单字 query 不返回空集且响应含降级标记）
- [x] 4.5 接入双路召回与 RRF 融合：两路并行、过滤条件同构、融合后回表校验（验证：集成测试断言越权分片不进入任一路候选、融合排序稳定）
- [x] 4.6 实现 ES 索引全量重建：依据 MySQL 权威源重建，可手动与定时触发（验证：清空 ES 后可完整重建且分片数与权威源一致）
- [x] 4.7 ES 写入失败时不确认消息、走重试，保证与 Qdrant 索引最终一致（验证：模拟 ES 写入失败后重投，最终两索引分片集合一致）

## 5. 多实例加固（阶段五）

- [x] 5.1 引入基于 MySQL 的分布式锁（ShedLock 或等价），对账、全量重建、PENDING 补偿扫描、ES 索引重建任务接入（验证：多实例同时触发时仅一个实例执行，其余跳过）
- [x] 5.2 校验锁超时大于任务最长执行时间，避免任务未完成锁已释放（验证：长任务场景下其他实例不并发进入）
- [x] 5.3 对账任务扩展：比对 MySQL 与 ES 的分片集合，区分缺失/多余/状态不一致三类并自动修复，超阈值告警（验证：模拟两侧不一致后自动修复并产生告警记录）
- [x] 5.4 验证多实例下消息不被重复业务处理（验证：两个实例接同一主题，批量消息处理次数等于消息数）

## 6. 文档同步（阶段六）

- [x] 6.1 更新 README §1.4 D1 决策：关键词召回由 MySQL FULLTEXT 改为 Elasticsearch BM25，并记录移除 MySQL FULLTEXT 索引（验证：README 与实现一致）
- [x] 6.2 更新 README §2.3.3：实现说明改为 `EsKeywordIndex`，删除 MySQL FTS 限制描述，补 ES 分词与单字降级约定（验证：README 与实现一致）
- [x] 6.3 更新 README §2.4 检索链路、§2.9 表清单（补 FULLTEXT 移除与 `mq_idempotent` 用途升格）、§4 决策表、§5 迭代路径、§7.2 降级矩阵与 MQ 可靠性、§7.4 索引与容量（验证：README 无残留 MySQL FTS 相关表述）
- [x] 6.4 在 README 记录多实例部署约束：定时任务互斥、幂等跨实例、探针语义、优雅停机（验证：README 覆盖全部多实例相关约定）

## Workflow follow-up

- 实现阶段优先验证 Spring AI Alibaba 与 Spring Boot 3.3.x 的版本兼容性（design D11）；若无兼容版本，Embedding 接入改用 Spring AI 原生 `EmbeddingModel` 抽象，无需改动本变更的任务拆分。
- 确定 ES 集群部署形态与 IK 插件安装方式后，补充部署前置检查清单（design Open Questions）。
- 压测后标定 `mq_idempotent` 清理周期与消息最大重投窗口的具体取值。
- `init-mysql-schema` 变更归档前，确认其 `event-delivery-storage` 能力与本变更 `mq-ingestion` 能力不重复定义 `tx_log` 需求（design「与 init-mysql-schema 变更的衔接」）。

