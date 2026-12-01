# Spec Delta

## ADDED Requirements

### Requirement: 重新入库的分片重新生效

系统 SHALL 使被重新入库的分片重新处于生效状态。内容寻址命中的既有分片行 SHALL 被置为生效，SHALL NOT 因先前被置为失效而停留在失效状态。

#### Scenario: 已失效分片被重新入库后恢复生效

- **WHEN** 一个已被置为失效的分片随文档新版本重新入库
- **THEN** 该分片的状态为生效，且参与检索

#### Scenario: 重新入库不产生重复行

- **WHEN** 同一分片内容被再次入库
- **THEN** 权威源中该文档的分片数量不变，且该分片只有一行

