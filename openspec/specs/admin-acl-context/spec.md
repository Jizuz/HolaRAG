# admin-acl-context Specification

## Purpose
定义知识库管理面向调用方暴露「可见业务域与授权组」的契约：前端据此渲染下拉，
不再自带与引擎不一致的硬编码词表。

## Requirements

### Requirement: 管理面须返回调用方可见的业务域与授权组

系统 SHALL 提供只读端点，返回调用方可见的业务域集合与授权组集合，
其数据来源为授权映射（用户 → 授权组 → 业务域）。
系统 SHALL NOT 返回调用方不可见的业务域或授权组。

#### Scenario: 返回可见业务域与授权组

- **WHEN** 一个用户查询管理面上下文
- **THEN** 系统返回其可见的业务域集合与授权组标识集合

#### Scenario: 缺少身份时拒绝

- **WHEN** 请求缺少最终用户身份
- **THEN** 系统返回 401，且不进入业务处理

### Requirement: 可见范围按 scope 收窄

系统 SHALL 按功能 scope 收窄可见业务域——scope 只能收窄，不能扩大。

#### Scenario: scope 收窄后返回更小的集合

- **WHEN** 用户的 scope 只覆盖部分业务域
- **THEN** 返回的业务域集合是该子集
