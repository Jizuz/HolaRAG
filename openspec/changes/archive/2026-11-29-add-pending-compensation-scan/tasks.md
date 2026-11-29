# Tasks

> 实施遵循 **TDD 红绿**：每组先写失败用例并确认红，再写实现转绿。

## 1. 补偿扫描逻辑

- [x] 1.1 **【红】** 编写 `PendingCompensationScannerTest`（真实 MySQL）：滞留超阈值的 PENDING 文档被重新投递；未超阈值的不被投递；`tx_log` 无 COMMITTED 记录时**不投递且计入人工介入**；扫描结果区分「重新投递」与「人工介入」两类（验证：先红）
- [x] 1.2 实现 `PendingCompensationScanner`：按 `(status, updated_at)` 索引扫描 `PENDING`，批量查 `tx_log` 取载荷，**用普通消息重新投递**（重投必须是普通消息：事务消息不支持批量/延时，重复写 tx_log 会撞唯一键）（验证：1.1 用例转绿）
- [x] 1.3 **【红】** 编写 `PendingCompensationIdempotencyTest`：同一文档被重复投递并多次消费后，分片数量与内容不变（验证：先红）
- [x] 1.4 验证重复投递的幂等（内容寻址分片 + 消费幂等），必要时补消费侧幂等（验证：1.3 用例转绿）

## 2. 定时触发与多实例互斥

- [x] 2.1 **【红】** 编写 `PendingCompensationTaskTest`：未获取任务锁时跳过（不投递）；获取后执行扫描并释放锁（验证：先红）
- [x] 2.2 实现 `PendingCompensationTask`：`@Scheduled` 触发 + `TaskLock` 互斥（进程内锁在多实例下无效，必须用共享存储）（验证：2.1 用例转绿）
- [x] 2.3 装配：`TaskLock` Bean（`JdbcTaskLock`）、`@EnableScheduling`、`application.yml` 增加扫描间隔与滞留阈值（默认 10 分钟）（验证：应用可启动；参数可绑定）

## 3. 文档

- [x] 3.1 更新 README §2.5.1：标注 PENDING 补偿扫描已落地，写明扫描条件、判定与兜底；标注 §7.2 剩余的 DLQ 人工重投（验证：README 与实现一致）
