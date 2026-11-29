# ops-governance-storage Specification

## Purpose
定义数据一致性对账、全量重建、失败任务与死信复核的持久化结构，使数据修复过程可观测、可暂停续跑、可人工介入。

## Requirements

### Requirement: 对账结果按差异类型记录

系统 SHALL 在 `reconcile_report` 表记录每次对账的缺失数、多余数、状态不一致数、已修复数、是否超过阈值以及差异明细与起止时间。

#### Scenario: 差异超阈值需标记

- **WHEN** 对账发现缺失数、多余数或状态不一致数超过既定阈值
- **THEN** 该报告的 `threshold_exceeded` 为 1，使告警可据此触发

#### Scenario: 差异明细可追溯修复动作

- **WHEN** 一条对账报告包含差异明细
- **THEN** 明细以 JSON 数组保存，足以定位并回滚对应修复动作

### Requirement: 全量重建可暂停与续跑

系统 SHALL 在 `rebuild_task` 表记录重建任务的进度游标、总量、已处理量、限速阈值与状态，使重建可被暂停后从游标续跑。

#### Scenario: 暂停后记录进度

- **WHEN** 重建任务被置为 `PAUSED`
- **THEN** 其进度游标与已处理量保持不变，可供后续续跑使用

#### Scenario: 重建任务状态取值受限

- **WHEN** 尝试将 `status` 写入 `RUNNING`、`PAUSED`、`DONE`、`FAILED` 之外的值
- **THEN** 数据库拒绝该写入

### Requirement: 失败任务可运营

系统 SHALL 在 `ingest_task` 表记录解析、切分、向量化三类任务的状态机、重试次数与最近一次原始异常，使失败任务可被查询并重试。

#### Scenario: 同一文档同一版本的同类任务唯一

- **WHEN** 对相同 `(doc_id, version, task_type)` 再次写入任务
- **THEN** 数据库拒绝该写入

#### Scenario: 保留原始异常供排查

- **WHEN** 任务失败并写入 `last_error`
- **THEN** 该异常内容可被管理端读取，用于定位失败原因

#### Scenario: 任务状态取值受限

- **WHEN** 尝试将 `status` 写入 `PENDING`、`RUNNING`、`SUCCESS`、`FAILED` 之外的值
- **THEN** 数据库拒绝该写入

### Requirement: 死信消息可人工复核与重投

系统 SHALL 在 `dlq_review` 表记录进入死信队列的消息、失败原因与人工处置状态，使死信可被查看并重投。

#### Scenario: 死信初始待处理

- **WHEN** 一条死信消息被记录
- **THEN** 其 `status` 为 `PENDING`，可被管理端列表查询

#### Scenario: 处置状态取值受限

- **WHEN** 尝试将 `status` 写入 `PENDING`、`REPROCESSED`、`DISCARDED` 之外的值
- **THEN** 数据库拒绝该写入
