# Proposal

## Why

HolaRAG 目前只有架构文档与 MySQL DDL，尚无任何可运行代码。本变更把三处关键技术选型一次性落地：**关键词召回由 Elasticsearch BM25 承担**（替代 MySQL FULLTEXT）、**RocketMQ 接入方式对齐 mcp-servers 的既有实现**（gRPC 客户端 + Proxy 端点 + SimpleConsumer 拉模式）、**工程形态落为 Spring Boot + Maven 并支持多实例部署**。

其中「可多实例部署」是本变更的硬约束，它直接否决了两个原设计中的单机假设：进程内 BM25 索引与进程内消费幂等集合在多实例下均无法保证正确性，必须改为 ES 共享索引与数据库幂等表。

## What Changes

- **【BREAKING】关键词召回由 MySQL FULLTEXT 改为 Elasticsearch BM25**
  - `KeywordIndex` 抽象接口保留，V1.0 实现由 `MysqlFtsKeywordIndex` 改为 `EsKeywordIndex`；
  - MySQL `doc_chunk.chunk_text` 上的 FULLTEXT(ngram) 索引**移除**（避免双份正文与写放大），新增迁移脚本 DROP 该索引；
  - ES 作为**可重建的派生索引**接入：MySQL 仍是 chunk 正文与权限的唯一权威源；
  - ES 索引字段与 Qdrant payload 保持同构过滤维度（`tenant_id` / `biz_domain` / `permission_tag` / `acl_group`），两路召回的过滤语义必须一致。
- **RocketMQ 接入方式对齐 mcp-servers**
  - 采用 `rocketmq-client-java` gRPC 客户端 + Proxy 端点（`rocketmq.proxy-endpoint`），非 Spring Boot Starter 绑定；
  - 消费端沿用 mcp-servers 的 **SimpleConsumer 拉模式**：手动 `ack`、不可见时长驱动重试、超限进死信、tag 表达式订阅、基类模板 + 生命周期启动器；
  - **生产端保留 README D6/D8 已定稿的 RocketMQ 事务消息**（半消息 + 本地事务 + 事务回查），消费端模型不受生产端影响，两者可并存；
  - 消费幂等由**进程内集合改为数据库 `mq_idempotent` 表**——mcp-servers 的 `HANDLED_MSG_IDS` 内存集合在多实例下不成立。
- **工程形态落为 Spring Boot + Maven**
  - 建立 Maven 工程，`spring-boot-starter-parent` 3.3.4 + Java 17，与 mcp-servers 版本对齐；
  - 引入 `rocketmq-client-java`、Elasticsearch Java 客户端、Flyway、MySQL 驱动；
  - 支持多实例部署：实例标识、优雅停机、健康/就绪探针、配置外置。
- **多实例定时任务互斥**
  - 对账、全量重建、PENDING 补偿扫描等定时任务在多实例下会并发执行，引入基于 MySQL 的分布式锁（ShedLock）保证同一时刻仅一个实例执行。
- **README 同步更新**：D1 决策改写、§2.3.3 KeywordIndex 实现说明、§2.9 表清单、§5 迭代路径、§7.2 稳定性章节。

## Capabilities

### New Capabilities

- `keyword-retrieval`：以 Elasticsearch BM25 承担关键词召回通路，包括索引结构、中文分词、与向量通路同构的权限过滤、以及派生索引相对权威源的一致性保障。
- `mq-ingestion`：RocketMQ 接入契约，含生产端事务消息与回查、消费端拉模式重试与死信、跨实例的消费幂等与版本过期丢弃。
- `app-runtime`：Spring Boot + Maven 工程形态与多实例运行契约，含依赖基线、实例标识、优雅停机、探针、配置外置与定时任务互斥。

### Modified Capabilities

无。`init-mysql-schema` 变更已完成但尚未归档，其能力尚未进入 `openspec/specs/`，因此本变更以新增能力描述；两者在归档时的对齐事项记于 `design.md` 与 `tasks.md`。

## Impact

- **代码**：新增完整 Maven 工程骨架（`pom.xml` + `src/main/java` + `src/main/resources`），当前仓库仅有 `src/main/resources/db/migration/` 下的 DDL。
- **数据库**：新增迁移脚本移除 `doc_chunk` 的 FULLTEXT 索引；`mq_idempotent` 表的用途由「可选去重」升格为「跨实例幂等的必要载体」。
- **新增基础设施依赖**：Elasticsearch 集群（需 IK 中文分词插件）、RocketMQ Proxy。
- **运维**：ES 索引需与 MySQL 内容保持可重建关系；定时任务需分布式锁；探针与优雅停机行为需适配多实例滚动发布。
- **构建**：本地 Maven 仓库已缓存 `rocketmq-client-java` 5.2.2、`spring-boot-starter-parent` 3.3.4、`spring-ai-bom` 1.1.0-M3、spring-cloud-alibaba 2023.0.1.0；**Elasticsearch 客户端与 Spring AI Alibaba 未缓存，首次构建需联网下载**。
- **文档**：README 的 D1 决策、KeywordIndex 实现、表清单、迭代路径、稳定性章节需同步改写，避免文档与实现分叉。

