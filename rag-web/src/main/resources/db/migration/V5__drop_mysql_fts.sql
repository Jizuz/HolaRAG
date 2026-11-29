-- ============================================================
-- V1.2 关键词召回由 MySQL FULLTEXT 改为 Elasticsearch BM25
-- 对应 README §2.3.3 / §7.4，OpenSpec 变更 adopt-es-bm25-and-springboot-runtime
--
-- 移除 doc_chunk.chunk_text 上的 FULLTEXT(ngram) 索引：
--   1. 正文若在 MySQL 全文索引与 ES 中各存一份，写放大与存储成本翻倍；
--   2. 两边分词规则不同（MySQL ngram vs ES IK/standard），会导致
--      「MySQL 能查到、ES 查不到」或反之的困惑行为；
--   3. ES 明确定位为**可重建的派生索引**，正文权威源始终是 MySQL，
--      移除 FULLTEXT 不损失可恢复性（可由 ES 全量重建任务恢复）。
--
-- ES 不可用时关键词通路降级为纯向量召回（mode=no_keyword），检索不失败。
-- ============================================================

ALTER TABLE doc_chunk DROP INDEX ft_chunk_text;

