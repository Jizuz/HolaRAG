# Proposal

## Why

RocketMQ 事务消息存在一个**理论上的静默丢弃窗口**：回查次数耗尽
（`transactionCheckMax` 默认 15 次、`transactionCheckInterval` 默认 60s）后，Broker 会丢弃消息。
此时权威源里的文档停在 `status='PENDING'`，**永远不会被解析、切分、索引**——
而这条链路上没有任何其它环节会把它捞回来。

§2.5.1 明确要求保留 **PENDING 补偿扫描**作为第三道兜底；§2.5.4 的对账任务比对的是
chunk_id 集合，**发现不了「文档根本没进 chunk 表」这种整链断流**。

## What Changes

- **新增 PENDING 补偿扫描**：定时扫描 `doc_info.status='PENDING'` 且 `updated_at` 超过阈值
  （默认 10 分钟）的文档；
  - 在 `tx_log` 中存在 `COMMITTED` 的 UPSERT 记录 → 说明事务已提交但消息未被消费
    → **用普通消息重新投递**（重投必须是普通消息：事务消息不支持批量/延时，
    且重复写 tx_log 会撞唯一键 `(aggregate_id, version, operation)`）；
  - `tx_log` 中无对应记录 → 事务未提交，文档本不该处于 PENDING → **告警并计入人工介入清单**；
- **多实例互斥**：扫描基于共享存储的锁（`TaskLock`），同一时刻只有一个实例执行；
- **幂等**：重新投递走的是同一条解析链路，分片按内容寻址，重复消费不产生重复分片。

> **无破坏性变更**：既有表结构、既有接口、既有能力规格均不变。

## Capabilities

### New Capabilities

- `pending-compensation-scan`: 待处理文档补偿扫描的契约——扫描条件、重新投递与人工介入的判定、
  多实例互斥与重复投递的幂等性。

### Modified Capabilities

无。既有 `document-metadata-storage`（PENDING 状态与索引）、`mq-ingestion`（事务消息）
的要求均不变——本变更是补上兜底执行者。

## Impact

**新增代码**

| 模块 | 内容 |
|---|---|
| `rag-web/ingest` | `PendingCompensationScanner`（扫描与重新投递）、`PendingCompensationTask`（定时触发 + 互斥） |

**改动代码**

- `rag-web`：装配 `TaskLock`（`JdbcTaskLog` 实现）与定时任务；开启 `@EnableScheduling`；
  `application.yml` 增加扫描间隔与滞留阈值。
- `README.md` §2.5.1：标注补偿扫描已落地。

**依赖**：不引入新三方库。

**数据**：不新增表、不新增列（`doc_info(status, updated_at)` 与
`tx_log(aggregate_id, version, operation)` 索引已就位）。

**明确不在本变更范围**

1. **PARSING 状态卡死的处理**——当前只扫 PENDING；PARSING 卡死（进程在解析中崩溃）
   由对账任务与任务状态机覆盖，属后续变更；
2. **DLQ 人工重投**（§7.2 第 4 项）——`dlq_review` 表已就位，管理端另做。
