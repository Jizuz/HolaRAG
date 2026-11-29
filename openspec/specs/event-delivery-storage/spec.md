# event-delivery-storage Specification

## Purpose
定义 RocketMQ 事务消息的本地事务日志与消费幂等结构，使跨系统的 MySQL 写入与消息投递保持最终一致，且事务结论在服务重启后仍可被回查。

## Requirements

### Requirement: 本地事务结论持久化

系统 SHALL 提供 `tx_log` 表记录每次消息事务的本地事务结论，包含事务标识、聚合 ID、租户、版本号、操作类型、结论状态与事件载荷。

#### Scenario: 事务提交后结论可查

- **WHEN** 本地事务提交成功并写入 `tx_log`
- **THEN** 该记录以 `status = 'COMMITTED'` 存在，且可按事务标识查出其版本号与操作类型

#### Scenario: 事务标识唯一

- **WHEN** 写入一个已存在的 `tx_id`
- **THEN** 数据库拒绝该写入

#### Scenario: 同一聚合的同版本同操作唯一

- **WHEN** 对相同的 `(aggregate_id, version, operation)` 组合再次写入
- **THEN** 数据库拒绝该写入

#### Scenario: 结论状态取值受限

- **WHEN** 尝试将 `status` 写入 `COMMITTED` 或 `ROLLBACK` 之外的值
- **THEN** 数据库拒绝该写入

#### Scenario: 操作类型取值受限

- **WHEN** 尝试将 `operation` 写入 `UPSERT` 或 `DELETE` 之外的值
- **THEN** 数据库拒绝该写入

### Requirement: 回查可判定事务结论

系统 SHALL 使事务回查能够仅依据持久化状态得出结论：查到记录时按其状态判定，查不到记录时判定为未定，交由消息中间件继续回查。

#### Scenario: 查到已提交结论

- **WHEN** 按事务标识查询 `tx_log` 得到一条 `status = 'COMMITTED'` 的记录
- **THEN** 回查判定为提交消息

#### Scenario: 查到已回滚结论

- **WHEN** 按事务标识查询 `tx_log` 得到一条 `status = 'ROLLBACK'` 的记录
- **THEN** 回查判定为回滚消息

#### Scenario: 查不到记录判定为未定

- **WHEN** 按事务标识查询 `tx_log` 无结果
- **THEN** 回查判定为未定，而非直接判定为回滚，使消息中间件可继续回查

### Requirement: 未完成事务可被扫描发现

系统 SHALL 提供按状态与更新时间组合的索引，使处于未完成状态且超过阈值的文档可被定时扫描发现。

#### Scenario: 扫描滞留的未完成文档

- **WHEN** 查询 `status = 'PENDING'` 且更新时间早于给定阈值的文档
- **THEN** 该查询可使用状态与更新时间的组合索引

### Requirement: 消费幂等以消息标识为键

系统 SHALL 提供 `mq_idempotent` 表，以消息标识与消费组联合为主键，防止同一消息被重复消费处理。

#### Scenario: 重复消费同一消息

- **WHEN** 同一 `msg_id` 在同一消费组下被记录两次
- **THEN** 第二次写入被数据库拒绝

#### Scenario: 不同消费组互不干扰

- **WHEN** 同一 `msg_id` 在不同消费组下各写入一次
- **THEN** 两次写入均成功

### Requirement: 索引版本记录向量空间

系统 SHALL 提供 `index_version` 表记录索引版本、Embedding 模型标识、向量维度、Qdrant collection 名称与状态，使同一 collection 内不会出现来自不同向量空间的向量。

#### Scenario: 索引版本状态取值受限

- **WHEN** 尝试将 `status` 写入 `BUILDING`、`ACTIVE`、`SWITCHING`、`RETIRED` 之外的值
- **THEN** 数据库拒绝该写入

#### Scenario: 记录新索引版本

- **WHEN** 为新的 Embedding 模型建立索引版本
- **THEN** 记录包含模型标识、向量维度与目标 collection 名称，状态为 `BUILDING`
