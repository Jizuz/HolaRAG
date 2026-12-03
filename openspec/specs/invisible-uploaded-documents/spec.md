# invisible-uploaded-documents Specification

## Purpose
定义「上传成功但检索不到」这一静默失效的防线：索引 mapping 必须与过滤语义一致，
写入闸门必须管住授权组归属并给权限标签兜底。

## Requirements

### Requirement: 关键词索引的过滤字段必须是 keyword

系统 SHALL 在使用既有索引前校验其过滤字段类型是否为 `keyword`。
系统 SHALL NOT 在 mapping 不符时继续用该索引做过滤召回。

#### Scenario: mapping 不符时判定为不符

- **WHEN** 既有索引的过滤字段被建成了 `text`
- **THEN** 系统判定该索引的 mapping 不符

#### Scenario: mapping 相符时判定为可用

- **WHEN** 既有索引的过滤字段均为 `keyword`
- **THEN** 系统判定 mapping 相符

### Requirement: mapping 不符时自动重建并回填

系统 SHALL 在发现索引 mapping 不符时重建索引，并从权威源回填全部分片。
系统 SHALL 在重建完成后记录可检索的分片数。

#### Scenario: 重建后分片数与权威源一致

- **WHEN** mapping 不符触发重建
- **THEN** 重建后的索引分片数与权威源中的生效分片数一致

### Requirement: 写入闸门须校验授权组归属

系统 SHALL 拒绝把内容写入调用方可见授权组之外的授权组。

#### Scenario: 指定他人授权组被拒

- **WHEN** 一个用户上传文档时指定了不属于其可见范围的授权组
- **THEN** 系统拒绝该次写入，且不留下任何数据

### Requirement: 未指定权限标签时从授权组推导

系统 SHALL 在调用方未指定权限标签时，从文档所属授权组推导权限标签。
系统 SHALL 在推导结果仍为空时，回退到调用方可见的权限标签。

#### Scenario: 未指定标签时按授权组标签写入

- **WHEN** 一个用户上传文档时未指定权限标签
- **THEN** 系统以该文档所属授权组的权限标签作为分片的权限标签

### Requirement: 检索审计须能真正落库

系统 SHALL 在写入检索审计时提供非空租户标识。
系统 SHALL NOT 因审计写入失败而影响检索结果（旁路）。

#### Scenario: 审计记录带租户落库

- **WHEN** 一次检索完成
- **THEN** 审计记录写入 `audit_query_log`，含租户、调用方、候选数与返回条数
