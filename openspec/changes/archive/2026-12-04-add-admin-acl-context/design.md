# Design

## 目标

给管理面补一个只读的「可见范围上下文」出口，让前端的下拉以引擎为准。

## 做法

**复用既有链路，不另起炉灶**：`GatewayIdentityResolver.resolve(identity)` 已经算出
`Visibility`（租户 / 可见业务域 / 可见权限标签 / 可见授权组），端点只是把它原样交出去。

```
GET /api/v1/admin/acl-context
  → GatewayAuthFilter（网关凭证 + 身份头）
  → AdminAclContextController
  → AdminAclContextService → GatewayIdentityResolver → Visibility
  → {tenantId, bizDomains, aclGroups, permissionTags}
```

## 关键取舍

| 取舍 | 决定 | 理由 |
|---|---|---|
| 端点归属 | 独立控制器 `AdminAclContextController`（`/api/v1/admin/acl-context`） | 与文档 CRUD 不同职责；放在 `/admin/documents` 下会让「文档接口」背上一个非文档语义 |
| 是否新增持久化 | 否 | 可见范围已由 `acl_user_group` / `acl_group` 推导，不存在第二份真相 |
| 是否暴露给前端以外的调用方 | 否 | 只读、且是调用方自己的可见范围，不构成越权面 |
| 错误语义 | 401 缺身份 / 403 租户归属歧义 | 与既有管理面一致（403 = 身份合法但范围不可确定） |

## 风险

- **前端仍用硬编码词表**：端点只是出口，前端要改为「以端点返回值为准，失败时回退旧词表」；
- **授权组是写入必需项**：上下文返回的授权组是「可选集合」，选到不属于可见范围的组会被引擎拒绝，
  这由引擎侧的可见范围校验兜底（fail-safe）。
