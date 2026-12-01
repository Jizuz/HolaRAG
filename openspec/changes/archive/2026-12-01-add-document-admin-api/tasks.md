# Tasks

> 实施遵循 **TDD 红绿**：每组先写红用例（确认失败），再写实现（确认转绿）。
> 单元测试不依赖外部服务；涉及 MySQL 的集成测试沿用既有约定
> （`HOLA_RAG_MYSQL_URL`，不可用时 `assumeTrue` 跳过）。

## 1. 持久化层（rag-core/admin）

- [x] 1.1 新增迁移 `V7__document_title.sql`（`doc_info.title VARCHAR(255) NOT NULL DEFAULT ''`），并在本地库执行验证 Flyway 迁移成功（验证：`flyway_schema_history` 出现 V7 记录）
- [x] 1.2 **【红】** 编写 `AdminDocumentRepositoryIntegrationTest`：分页列表只返回指定租户与可见业务域的文档；默认排除 `DELETED`；按状态与标题关键字筛选；分页总数正确；详情在不可见业务域时查不到；分片统计只计生效分片（验证：先红）
- [x] 1.3 实现 `AdminDocumentRepository`（列表查询 + 计数 + 详情 + 分片统计），SQL 全部强制携带 `tenant_id` 条件（验证：1.2 用例转绿）
- [x] 1.4 **【红】** 补写侧用例：软删把该文档全部分片置 `DELETED` 且不波及其它文档的分片；恢复只影响目标文档；软删与文档状态变更同事务（验证：先红）
- [x] 1.5 实现软删 / 恢复 / 元数据更新（写入 `DocumentMetadataRepository`，与 `tx_log` 同事务），并保证「文档状态变更 + 分片失效 + tx_log 写入」处于同一事务（验证：1.4 用例转绿）

## 2. 管理面授权判定

- [x] 2.1 **【红】** 编写 `AdminScopeCheckerTest`：身份携带 `kb:{域}:write` 时放行；缺该 scope 时拒绝；读取判定不要求 write scope；scope 指向其它业务域时拒绝（验证：先红）
- [x] 2.2 实现 `AdminScopeChecker`（scope 解析复用 `kb:{业务域}:{动作}` 约定，写动作判定取动作部分）（验证：2.1 用例转绿）

## 3. 管理面编排服务（rag-web/admin）

- [x] 3.1 **【红】** 编写 `DocumentAdminServiceIntegrationTest`（可见范围收窄）：列表只返回可见业务域文档；按不可见业务域筛选报参数非法；详情对不可见文档返回「不存在」；写操作在缺少 write scope 时被拒且**不产生任何数据变更**（验证：先红）
- [x] 3.2 实现 `DocumentAdminService` 的列表与详情（可见范围 = 租户 ∩ 可见业务域）（验证：3.1 用例转绿）
- [x] 3.3 **【红】** 编写 `DocumentAdminServiceIntegrationTest`（写操作）：软删在同一事务内置文档与分片为 `DELETED` 并投递 `operation=DELETE` 的事务消息；编辑递增版本并投递 UPSERT 消息；恢复拒绝非已删除文档；重建索引递增版本（验证：先红）
- [x] 3.4 实现 `DocumentAdminService` 的编辑 / 软删 / 恢复 / 重建索引（复用 `TxMessageProducer.sendInTransaction`，与上传路径同构）（验证：3.3 用例转绿）
- [x] 3.5 **【红】** 补 `DocumentAdminServiceIntegrationTest`（编辑的越权与版本语义）：把文档移到不可见业务域被拒绝且版本不变；编辑后版本号递增（验证：先红）
- [x] 3.6 实现编辑的目标业务域校验与版本推进（验证：3.5 用例转绿）

## 4. HTTP 层（rag-web/admin）

- [x] 4.1 **【红】** 编写 `DocumentAdminControllerTest`（MockMvc）：缺少身份返回 401 且不进入业务处理；缺少 write scope 返回 403；文档不可见返回 404；恢复非已删除文档返回 409；列表参数非法（size 超限）返回 400；错误体不含堆栈（验证：先红）
- [x] 4.2 实现 `DocumentAdminController` 与请求/响应模型（`/page`、`/{docId}`、`PUT`、`DELETE`、`/restore`、`/reindex`），错误体不含堆栈与内部细节（验证：4.1 用例转绿）
- [x] 4.3 **【红】** 补 `DocumentAdminControllerTest`：成功路径的响应结构（列表含 total/page/size/items；写操作返回 docId/status/version）（验证：先红）
- [x] 4.4 补齐成功路径的响应映射（验证：4.3 用例转绿）

## 5. 既有链路的必要修正

- [x] 5.1 **【红】** 编写 `ChunkStoreIntegrationTest` 用例：已失效分片随新版本重新入库后状态回到 `ACTIVE`；分片行数不变（验证：先红）
- [x] 5.2 修改 `JdbcChunkStore` 的 `ON DUPLICATE KEY UPDATE`，补 `status = 'ACTIVE'`（验证：5.1 用例转绿，且既有入库集成测试不回退）
- [x] 5.3 **【红】** 编写 `DocumentChangeHandlerDeleteTest`：`operation=DELETE` 的事件不分流到解析入库，而是查出该文档分片并投递分片删除事件；版本低于权威源当前版本的删除事件被跳过；关于已删除文档的 UPSERT 事件被丢弃（验证：先红）
- [x] 5.4 实现 `DocumentChangeHandler` 的删除事件分支（版本判定 + 分片删除事件投递）（验证：5.3 用例转绿）
- [x] 5.5 **【红】** 编写 `DocumentIndexConsumerDeleteTest`：删除事件到达时该分片在权威源仍为 `ACTIVE`，则不从索引移除（验证：先红）
- [x] 5.6 实现索引侧删除前的权威源分片状态复核（验证：5.5 用例转绿）

## 6. 标题字段与装配

- [x] 6.1 **【红】** 编写上传链路用例：上传时 `doc_info.title` 为文件名去扩展名的结果（验证：先红）
- [x] 6.2 实现上传时推导并写入标题（`DocumentUploadService` + `DocumentMetadataRepository.insertPendingDocument`）（验证：6.1 用例转绿）
- [x] 6.3 在 `IngestConfig` 装配管理面 Bean（仓储、编排、控制器、授权判定），并验证应用可启动、端点可路由（验证：`/api/v1/admin/documents/page` 在带身份头时可达）

## 7. 文档与跨仓收口

- [x] 7.1 更新 `README.md`：§2.1 补管理面端点契约、§2.5.2 补软删落地方式、§7.1.1 补 `kb:{业务域}:write` scope 约定与网关侧待办（验证：README 与实现一致）
- [x] 7.2 修正 `mcp-servers/README.md` 中仍写着 `/rag/admin/doc/*` 9 组管理接口的段落（该接口已随 RAG 迁移删除），改为指向 HolaRAG 管理面基址（验证：仓库内不再有指向已删接口的说明）
- [x] 7.3 全量回归：`mvn test` 全绿（验证：全部模块测试通过，openspec validate 通过）

## Workflow follow-up

- 归档本变更（`$openspec-archive-change`），把 `document-admin-api` 增量合入主规范。
- DubheHub 网关注入 `X-User-Scopes`（形如 `kb:{业务域}:write`）——网关仓库范围，
  不在本变更内；未补齐前管理写操作一律 403。
- chatte 前端切换到 `/api/v1/admin/documents` 基址。
