-- ============================================================
-- V1.1 向量通路多通道容灾
-- 对应 OpenSpec 变更 add-embedding-failover
--
-- 为什么需要：
--   向量通路此前只有一个 Embedding 模型（百炼 text-embedding-v3），它是**公有云单点**：
--   模型服务不可用、限流或 api-key 失效时，整条向量召回直接消失，检索退化为 BM25——
--   表现为「召回率莫名下跌」而非报错。接入本地 Ollama 作备用后，
--   需要回答一个此前不存在的问题：**每个通道各自写进去了多少分片？**
--
--   doc_chunk.vector_indexed 只有一个布尔值，表达不了多通道：
--   它只能说明「已写入至少一个向量库」，无法回答「备用通道缺哪些分片」。
--   而这个答案决定了容灾是否真的就绪——
--   备用通道空着的时候，故障转移只会切到一个空索引（返回 0 条），比不做容灾更糟。
--
-- 语义：
--   chunk_vector_state —— (分片, 通道) 粒度的写入状态，既是**回填任务的缺口表**，
--                        也是**备用索引覆盖率**的数据来源。
--   vector_source     —— 检索侧实际生效的向量通道，落进检索审计，
--                        使「主通道长期挂着、一直用备用」这件事可以被按通道聚合发现。
--
-- 兼容性：只增表与增可空列，既有行不受影响。
-- ============================================================

CREATE TABLE IF NOT EXISTS chunk_vector_state (
    chunk_id   CHAR(36)     CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '分片 ID',
    channel_id VARCHAR(64)  NOT NULL COMMENT '向量通道标识（一模型一 collection）',
    indexed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '写入时间',

    PRIMARY KEY (chunk_id, channel_id),
    KEY idx_vector_state_channel (channel_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4
  COMMENT = '通道级向量写入状态：备用索引的缺口表与覆盖率来源';

ALTER TABLE audit_query_log
    ADD COLUMN vector_source VARCHAR(64) DEFAULT NULL
        COMMENT '实际生效的向量通道标识，向量通路未生效时为空' AFTER mode;
