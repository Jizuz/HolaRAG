# Proposal

## Why

知识库管理面（chatte 前端）要能上传、编辑文档，就绕不开两份数据：**可选的业务域**与**可用的授权组**：

- 上传必须指定业务域与授权组——缺授权组的分片会被引擎拒绝入库（上传成功但搜不到）；
- 前端目前用的是**硬编码词表**（`cardio_health` 等，来自旧 mcp-servers 的 `kb_doc.doc_group`），
  而引擎的 `biz_domain` 是**数据驱动**的（由 `acl_user_group` → `acl_group.biz_domain` 推导）——
  两者对不上时，前端能选的域往往不在调用方可见范围内，上传直接被 403；
- 更隐蔽的一处：编辑弹窗的下拉里**没有文档当前所在的域** → 浏览器回退显示第一项 →
  保存时把业务域悄悄改成别的域（可见范围被无意收窄或放大）。

引擎侧其实早就能算出这两份数据（`GatewayIdentityResolver` → `Visibility`），
只是没有一个出口把它交给前端。

## What Changes

- 新增管理面**只读**端点 `GET /api/v1/admin/acl-context`：
  返回调用方的可见业务域、可见授权组、租户与权限标签；
- 端点只返回**调用方自己可见**的数据：可见范围由授权映射推导，scope 只能收窄；
- 错误语义与既有管理面一致：401 缺身份、403 租户归属歧义。

## Capabilities

### New Capabilities

- `admin-acl-context`: 管理面可见范围上下文（业务域 / 授权组 / 租户 / 权限标签）的查询契约。

### Modified Capabilities

（无）
