package com.holarag.web.ingest;

import com.holarag.core.vector.VectorChannelState;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 通道级向量写入状态（MySQL {@code chunk_vector_state}）。
 *
 * <p>写入状态用于回答两个问题：
 * <ol>
 *   <li><b>缺口</b>：权威源里有、但某通道没有的分片 —— 回填任务的目标；</li>
 *   <li><b>覆盖率</b>：某通道已索引的分片数 —— 备用通道是否真的就绪。</li>
 * </ol>
 */
public class VectorChannelStateRepository implements VectorChannelState {

    private static final Logger log = LoggerFactory.getLogger(VectorChannelStateRepository.class);

    private final JdbcTemplate jdbcTemplate;

    public VectorChannelStateRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void markIndexed(String chunkId, String channelId) {
        // 幂等：同一分片在同一通道重复写入只保留一条状态
        jdbcTemplate.update("""
                INSERT INTO chunk_vector_state (chunk_id, channel_id)
                VALUES (?, ?)
                ON DUPLICATE KEY UPDATE indexed_at = CURRENT_TIMESTAMP(3)
                """, chunkId, channelId);
    }

    @Override
    public List<String> listMissingChunkIds(String channelId, int limit) {
        return jdbcTemplate.queryForList("""
                SELECT c.chunk_id
                FROM doc_chunk c
                JOIN doc_info d ON d.doc_id = c.doc_id
                WHERE c.status = 'ACTIVE' AND d.status = 'ACTIVE'
                  AND NOT EXISTS (
                      SELECT 1 FROM chunk_vector_state s
                      WHERE s.chunk_id = c.chunk_id AND s.channel_id = ?)
                ORDER BY c.created_at
                LIMIT ?
                """, String.class, channelId, limit);
    }

    @Override
    public long countIndexed(String channelId) {
        Long count = jdbcTemplate.queryForObject(
                "SELECT COUNT(1) FROM chunk_vector_state WHERE channel_id = ?",
                Long.class, channelId);
        return count == null ? 0L : count;
    }
}
