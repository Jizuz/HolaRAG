# Tasks

> 实施遵循 **TDD 红绿**：先写红用例（确认失败），再写实现（确认转绿）。

## 1. 索引 mapping 自愈

- [x] 1.1 **【红】** `EsIndexManagerIntegrationTest`：索引被建成 `text` 字段时，mapping 校验判定为不符；建成 `keyword` 时判定为相符
- [x] 1.2 实现 `ensureIndexWithMappingCheck()`（只读校验，不破坏索引）
- [x] 1.3 **【红】** `KeywordIndexRebuildServiceTest`：重建后写入的分片数与权威源生效分片数一致
- [x] 1.4 实现 `ChunkIndexSource` / `JdbcChunkIndexSource`（读生效分片）+ `KeywordIndexRebuildService`（重建并回填）
- [x] 1.5 启动自愈组件（`ApplicationReadyEvent`：mapping 不符 → 重建并回填）

## 2. 写入闸门补齐

- [x] 2.1 **【红】** 写入闸门用例：指定他人授权组 → 403 且不落数据；未指定权限标签 → 按授权组标签落库
- [x] 2.2 `IngestPermit` 携带可见授权组与可见权限标签；`permit(...)` 校验授权组归属
- [x] 2.3 落库前按「指定 → 授权组标签 → 可见标签」推导权限标签

## 3. 文档与回归

- [x] 3.1 README §2.4/§2.11 补录：mapping 约束与自愈、闸门两项、已知限制（空标签分片）
- [x] 3.2 全量回归 + `openspec validate --strict`

## 4. 检索审计落库（顺带修掉的静默失效）

- [x] 4.1 **【红】** `RetrievalAuditServiceTest`：审计记录必须带非空租户（此前恒为 null，被 `audit_query_log.tenant_id` 非空约束拒绝，**审计从未真正落库**）
- [x] 4.2 `RetrievalAuditService.record(...)` 接收租户；`RetrieveController` 传入 `visibility.tenantId()`

## 5. 实测结论

- [x] 5.1 上传（未指定权限标签，授权组 `g_e2e`）→ 202 → `doc_info.permission_tag` 落为 `["tag-a"]`（按授权组推导）、状态 `ACTIVE`；
      检索该文档 → 召回 1 条；`audit_query_log` 新增一条（user_id=11 / tenant-1 / KEYWORD_ONLY / 返回 1 条）。
- [x] 5.2 启动自愈实测：既有索引 mapping 不符 → 告警并重建 → 回填分片数与权威源一致 → 检索由「恒空」变为可召回。
