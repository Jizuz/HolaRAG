# Spec Delta

## ADDED Requirements

### Requirement: 文档主表存储标题

系统 SHALL 在 `doc_info` 表存储文档标题，供管理面列表展示与标题检索使用。标题 SHALL 为非空字符串，缺失时 SHALL 以空串表示而非 NULL。

#### Scenario: 上传时写入标题

- **WHEN** 上传一个文件并写入 `doc_info`
- **THEN** 该行的 `title` 为由文件名推导的标题

#### Scenario: 既有行兼容空标题

- **WHEN** 读取一个 `title` 为空串的文档
- **THEN** 系统正常返回该文档，且不因标题为空而报错

#### Scenario: 标题可被更新

- **WHEN** 一个文档的标题被编辑
- **THEN** 该行的 `title` 更新为编辑后的值

