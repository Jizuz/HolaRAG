# access-control-storage Specification

## Purpose
定义授权组、用户组映射与检索审计的持久化结构，使服务端能从身份上下文解析出可见范围，并能还原任意一次检索的完整过程。

## Requirements

### Requirement: 授权组承载强约束

系统 SHALL 提供 `acl_group` 表存储授权组定义，每组归属于一个租户，包含组名称、语义说明与启用状态。

#### Scenario: 停用的组不参与可见性计算

- **WHEN** 某授权组的 `enabled` 为 0
- **THEN** 解析用户可见组集合时该组不计入结果

### Requirement: 用户到授权组的映射

系统 SHALL 提供 `acl_user_group` 表存储用户到授权组的映射，每条映射归属于一个租户，且同一用户与同一组的组合 MUST 唯一。

#### Scenario: 重复映射同一用户到同一组

- **WHEN** 对已存在的 `(user_id, group_id)` 组合再次写入映射
- **THEN** 数据库拒绝该写入

#### Scenario: 删除组时清理其成员映射

- **WHEN** 删除 `acl_group` 中的一行
- **THEN** `acl_user_group` 中指向该组的映射被级联删除

### Requirement: 可见性按组交集判定

系统 SHALL 以「用户可见授权组集合与文档授权组集合存在交集」作为组维度的可见性判定依据，组间为 OR 关系。

#### Scenario: 用户所属组与文档组有交集

- **WHEN** 用户属于组 `g_rd`，某文档的 `acl_group` 包含 `g_rd`
- **THEN** 该文档对该用户可见

#### Scenario: 用户所属组与文档组无交集

- **WHEN** 用户属于组 `g_rd`，某文档的 `acl_group` 包含 `g_hr`
- **THEN** 该文档对该用户不可见

### Requirement: 权限标签按 OR 语义判定

系统 SHALL 以「用户可见标签集合与文档权限标签集合存在交集」作为标签维度的可见性判定依据，标签间为 OR 关系。

#### Scenario: 标签部分命中即可见

- **WHEN** 文档 `permission_tag` 为 `["public","internal"]`，用户可见标签包含 `public`
- **THEN** 该文档对该用户可见

#### Scenario: 标签完全不相交则不可见

- **WHEN** 文档 `permission_tag` 为 `["public"]`，用户可见标签仅含 `secret`
- **THEN** 该文档对该用户不可见

### Requirement: 用户身份仅来自网关注入的身份头

系统 SHALL 以 Agent 网关注入的用户身份头作为最终用户身份的唯一来源，并据此计算可见范围。系统 SHALL NOT 接受用户身份作为业务入参或查询参数。

#### Scenario: 由身份头解析可见范围

- **WHEN** 请求携带网关注入的用户身份头，且该用户在授权组映射表中属于组 `g_rd`
- **THEN** 系统以该用户身份计算可见授权组集合，集合包含 `g_rd`

#### Scenario: 调用方在入参中指定用户身份

- **WHEN** 调用方在业务入参中携带用户身份字段
- **THEN** 系统忽略该入参，不以其作为身份依据

#### Scenario: 身份头缺失

- **WHEN** 请求未携带网关注入的用户身份头
- **THEN** 系统按无身份处理并拒绝该请求，不返回任何内容

### Requirement: 权限范围由服务端查表求交得出

系统 SHALL 依据身份头解析出的用户身份查询授权组映射表以计算可见范围，并 SHALL 将该结果作为检索过滤条件；系统 SHALL NOT 直接以调用方提供的 scope 字符串拼装权限。

#### Scenario: 用户无可见组

- **WHEN** 用户在授权组映射表中没有任何记录
- **THEN** 该用户的可见范围为空集，检索结果为空

### Requirement: 检索过程可审计可还原

系统 SHALL 在 `audit_query_log` 表记录每次检索的调用方、用户、租户、原始 query、两路候选数量、回表过滤后数量、被过滤的分片及原因、最终返回的分片、是否降级、检索模式与耗时。

#### Scenario: 按用户还原一次检索

- **WHEN** 给定一个 `user_id`
- **THEN** 可查出该用户的检索记录，并从中还原该次请求的召回、过滤与返回明细

#### Scenario: 被过滤分片以数组存储

- **WHEN** 写入一条 `filtered_chunk_ids` 为非数组值的审计记录
- **THEN** 数据库拒绝该写入
