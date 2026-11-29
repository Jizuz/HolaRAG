# keyword-retrieval Specification

## Purpose
定义以 Elasticsearch BM25 承担关键词召回通路的契约：索引结构与中文分词、派生索引相对权威源的一致性保障，以及与稠密向量通路同构的权限过滤。

## Requirements

### Requirement: 关键词召回由 Elasticsearch BM25 承担

系统 SHALL 通过 `KeywordIndex` 抽象以 Elasticsearch BM25 实现关键词召回，MySQL SHALL NOT 承担关键词召回职责。抽象接口 SHALL 保持与向量通路对称，使业务代码不感知底层实现。

#### Scenario: 关键词查询命中相关分片

- **WHEN** 以中文词组查询关键词通路
- **THEN** 系统返回按 BM25 相关度排序的分片标识集合，且返回结果带相关度分值

#### Scenario: 关键词通路不可用时降级

- **WHEN** 关键词通路不可用
- **THEN** 系统仅以稠密向量通路召回并在响应中标注降级状态，检索链路整体 SHALL NOT 因单路不可用而失败

### Requirement: 权威源与派生索引关系明确

系统 SHALL 以 MySQL 作为分片正文与权限的唯一权威源，Elasticsearch SHALL 为可重建的派生索引。分片正文 SHALL NOT 仅存在于 Elasticsearch。

#### Scenario: Elasticsearch 索引可从权威源重建

- **WHEN** Elasticsearch 索引丢失或需全量重建
- **THEN** 系统可依据 MySQL 中的分片记录重新构建索引，无需人工重新录入正文

#### Scenario: 权威源与派生索引不一致

- **WHEN** 定时对账发现某分片在权威源中为有效状态但派生索引中缺失
- **THEN** 系统自动补写该分片到派生索引并记录修复结果

### Requirement: 关键词索引支持中文分词

系统 SHALL 以中文分词器建立关键词索引，使中文词组与中英混排内容均可被检索。索引 SHALL 支持按文档类型区分的分词策略。

#### Scenario: 中文双字词可检索

- **WHEN** 以中文双字词检索包含该词的正文
- **THEN** 该分片被命中

#### Scenario: 单字符查询

- **WHEN** 以单个中文字符检索
- **THEN** 系统返回该字符所在分片的匹配结果，或在无法可靠匹配时降级为稠密向量通路并标注降级状态

### Requirement: 两路召回过滤条件同构

关键词通路与稠密向量通路 SHALL 施加同一组过滤条件，涵盖租户、业务域、权限标签与授权组。任一路遗漏过滤条件 SHALL 视为缺陷。

#### Scenario: 越权分片不进入关键词候选

- **WHEN** 用户对某分片无可见授权组
- **THEN** 该分片不出现在关键词通路的候选集合中

#### Scenario: 跨租户分片不进入候选

- **WHEN** 分片属于其他租户
- **THEN** 该分片不出现在任何通路的候选集合中

#### Scenario: 降级后过滤条件依然生效

- **WHEN** 关键词通路降级、仅稠密通路可用
- **THEN** 稠密通路返回的结果仍满足同一组过滤条件
