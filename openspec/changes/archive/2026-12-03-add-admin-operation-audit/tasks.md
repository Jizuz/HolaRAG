# Tasks

> 实施遵循 **TDD 红绿**：先写红用例（确认失败），再写实现（确认转绿）。

## 1. 存储

- [x] 1.1 迁移 `V8__admin_operation_audit.sql`：`audit_admin_log` 表（操作者/租户/业务域/文档/操作类型/结果/明细/时间 + 三个索引），只增不改
- [x] 1.2 验证迁移在本地库生效（`flyway_schema_history` 出现 V8；表与索引存在）

## 2. 审计写入

- [x] 2.1 **【红】** 编写 `AdminAuditServiceTest`：成功操作写入一条含用户/文档/操作类型/结果 OK 的记录；被拒操作写入 DENIED 且含原因；仓储抛异常时服务不抛（旁路）
- [x] 2.2 实现 `AdminAuditRecord` / `AdminAuditRepository` / `JdbcAdminAuditRepository` / `AdminAuditService`（验证：2.1 用例转绿）

## 3. 管理写操作接入

- [x] 3.1 **【红】** 编写 `DocumentAdminServiceAuditTest`：编辑 / 软删 / 恢复 / 重建索引各留一条审计；越权被拒留一条 DENIED；状态冲突被拒留一条 DENIED（验证：先红）
- [x] 3.2 `DocumentAdminService` 四个写操作接入审计（验证：3.1 用例转绿，既有管理面用例不回退）

## 4. 装配与文档

- [x] 4.1 装配审计仓储与服务（`AdminConfig`），并验证管理面端点仍可达（验证：装配测试通过）
- [x] 4.2 README §7.1 补录「管理操作可追溯」：记什么、为什么被拒也要记、审计失败不影响操作（验证：README 与实现一致）
- [x] 4.3 全量回归 + `openspec validate --strict`（验证：全部测试通过、规范校验通过）
