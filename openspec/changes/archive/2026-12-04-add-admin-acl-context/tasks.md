# Tasks

> 实施遵循 **TDD 红绿**：先写红用例（确认失败），再写实现（确认转绿）。

## 1. 契约与实现

- [x] 1.1 **【红】** 编写 `AdminAclContextControllerTest`：有身份 → 200 且返回业务域 / 授权组 / 租户 / 权限标签；缺身份 → 401 且不进入业务处理
- [x] 1.2 实现 `AdminAclContextOperation` / `AdminAclContextService`（复用 `GatewayIdentityResolver`，scope 只收窄）/ `AdminAclContextResponse` / `AdminAclContextController`（验证：1.1 用例转绿）
- [x] 1.3 `AdminConfig` 装配该端点（验证：装配后既有管理面用例不回退）

## 2. 前端与文档

- [x] 2.1 前端改用本端点渲染业务域 / 授权组下拉（失败时回退旧词表）
- [x] 2.2 README §2.11 补录端点与「下拉以引擎可见域为准」；mcp-servers 接入文档同步
- [x] 2.3 全量回归 + `openspec validate --strict`

## 3. 实测结论（浏览器端到端）

- [x] 3.1 chatte 前端：登录 → 管理页加载 → 上传（multipart，`bizDomain=hr` + `aclGroups=g_e2e`）→ 受理 202 →
      异步解析切分后 `doc_info` 转 `ACTIVE`、`doc_chunk` 带 `acl_group=["g_e2e"]` 生效；
      编辑 / 软删 / 恢复 / 重建索引均 202，审计表逐条留痕。
- [x] 3.2 `GET /api/v1/admin/acl-context` 返回 `{tenantId, bizDomains, aclGroups, permissionTags}`，
      无令牌 401；前端下拉随之只显示引擎给出的域（`hr`），本地词表仅作兜底。
