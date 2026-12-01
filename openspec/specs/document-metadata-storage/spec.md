# document-metadata-storage Specification

## Purpose
定义 RAG 引擎的文档与分片持久化结构，使 MySQL 成为权限、状态与内容的唯一权威源，并支撑按租户、业务域、权限标签与授权组进行检索过滤。

## Requirements

### Requirement: 文档主表存储权威元数据

系统 SHALL 在 `doc_info` 表存储每个文档的权威元数据，包含租户、对象存储 key、文档类型、业务域、归属部门、权限标签、授权组、状态、内容指纹与版本号。其中 `tenant_id`、`biz_domain`、`permission_tag`、`acl_group`、`status`、`content_hash` 与 `version` MUST 为非空。

#### Scenario: 写入一个待处理文档

- **WHEN** 上传一个文档并写入 `doc_info`
- **THEN** 该行 `status` 为 `PENDING`，`version` 为 1，`tenant_id` 与 `biz_domain` 取自请求上下文

#### Scenario: 文档状态取值受限

- **WHEN** 尝试将 `doc_info.status` 写入 `PENDING`、`PARSING`、`ACTIVE`、`DELETED`、`PARSE_FAILED` 之外的值
- **THEN** 数据库拒绝该写入

#### Scenario: 权限标签必须是数组

- **WHEN** 尝试将 `permission_tag` 或 `acl_group` 写入非 JSON 数组的值
- **THEN** 数据库拒绝该写入

### Requirement: 分片表存储分片内容与生命周期

系统 SHALL 在 `doc_chunk` 表存储文档分片，包含分片文本、章节路径、分块策略、租户、业务域、权限标签、授权组、内容指纹、向量索引标记、分片状态、所属版本与索引版本。其中 `chunk_text`、`tenant_id`、`biz_domain`、`permission_tag`、`acl_group`、`content_hash`、`status` 与 `version` MUST 为非空。

#### Scenario: 分片归属不存在的文档

- **WHEN** 插入一个 `doc_id` 在 `doc_info` 中不存在的分片
- **THEN** 数据库拒绝该写入

#### Scenario: 删除文档时级联清理分片

- **WHEN** 删除 `doc_info` 中的一行
- **THEN** 其 `doc_chunk` 行被级联删除

#### Scenario: 同一文档内内容相同的分片可共存

- **WHEN** 同一文档存在两个 `content_hash` 相同但 `occurrence_no` 不同的分片
- **THEN** 两者均可成功写入，且重复写入相同的 `(doc_id, content_hash, occurrence_no)` 被拒绝

### Requirement: 分片内容支持中文关键词检索

系统 SHALL 在 `doc_chunk.chunk_text` 上建立使用 ngram 分词器的全文索引，以支撑中文关键词召回通路。

#### Scenario: 中文词组命中

- **WHEN** 对 `chunk_text` 执行中文词组全文检索
- **THEN** 包含该词组的分片被返回，且在多文档语料下相关度分值随匹配程度产生区分

#### Scenario: 单字符查询不命中

- **WHEN** 对 `chunk_text` 执行单字符中文全文检索
- **THEN** 不返回结果；调用方 SHALL 将该情形降级为纯向量召回

### Requirement: 分片状态支持版本失效

系统 SHALL 以 `doc_chunk.status` 表达分片级生命周期，取值 `ACTIVE` 或 `DELETED`。文档内容变更后，旧版本的 ACTIVE 分片 MUST 被置为 `DELETED`。

#### Scenario: 旧版本分片失效后不再参与检索

- **WHEN** 文档版本从 1 递增到 2 且版本 1 的分片被置为 `DELETED`
- **THEN** 检索回表阶段按 `status = 'ACTIVE'` 过滤，不再返回版本 1 的分片

#### Scenario: 分片状态取值受限

- **WHEN** 尝试将 `doc_chunk.status` 写入 `ACTIVE` 或 `DELETED` 之外的值
- **THEN** 数据库拒绝该写入

### Requirement: 索引维度与向量版本绑定

系统 SHALL 在 `doc_chunk.index_version` 记录该分片向量所属的索引版本标识，使更换 Embedding 模型时新旧向量可被区分，避免跨向量空间检索。

#### Scenario: 分片尚未写入向量库

- **WHEN** 分片刚切分完成、尚未向量化
- **THEN** 其 `vector_indexed` 为 0，`index_version` 为空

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
