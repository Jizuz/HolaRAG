package com.holarag.core.ingest;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.chunking.Chunk;
import com.holarag.core.chunking.ChunkIdentity;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 基于 MySQL 的分片存储实现（写入 {@code doc_chunk}）。
 *
 * <p><b>内容寻址 + 幂等</b>：分片标识由 {@code doc_id + content_hash + occurrence_no}
 * 派生，同一份内容重复入库不会产生第二行（{@code ON DUPLICATE KEY UPDATE}），
 * 而文档版本推进时同一分片的 {@code version} 会被更新到新版本。
 *
 * <p><b>权限字段缺失的分片拒绝入库</b>：缺 {@code tenant_id} 或 {@code acl_group}
 * 的分片无法参与权限过滤，落库只会制造召不回来、也删不掉的脏数据。
 *
 * <p><b>原子性</b>：整批分片在一个事务里写入——要么全进，要么全不进。
 * 半写入的分片集合会让「解析失败不产生分片」的语义失效。
 */
public class JdbcChunkStore implements ChunkStore {

    private static final Logger log = LoggerFactory.getLogger(JdbcChunkStore.class);

    /** 拒绝原因里展示的正文长度上限，避免大段正文刷屏日志。 */
    private static final int CONTENT_PREVIEW_LENGTH = 80;

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;
    private final ChunkIdentity chunkIdentity = new ChunkIdentity();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public JdbcChunkStore(JdbcTemplate jdbcTemplate) {
        this(jdbcTemplate, new DataSourceTransactionManager(jdbcTemplate.getDataSource()));
    }

    public JdbcChunkStore(JdbcTemplate jdbcTemplate, PlatformTransactionManager transactionManager) {
        this.jdbcTemplate = jdbcTemplate;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    @Override
    public ChunkWriteResult save(String docId, long version, List<Chunk> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return new ChunkWriteResult(0, List.of());
        }

        List<Chunk> accepted = new ArrayList<>();
        List<ChunkWriteResult.RejectedChunk> rejected = new ArrayList<>();
        for (Chunk chunk : chunks) {
            if (!chunk.hasCompletePermissionFields()) {
                String reason = rejectionReason(chunk);
                rejected.add(new ChunkWriteResult.RejectedChunk(preview(chunk.content()), reason));
                log.warn("[ChunkStore] 分片被拒绝入库 docId={} reason={} preview={}",
                        docId, reason, preview(chunk.content()));
                continue;
            }
            accepted.add(chunk);
        }
        if (accepted.isEmpty()) {
            return new ChunkWriteResult(0, rejected);
        }

        // 标识派生：内容哈希按内容分组统计出现序号，保证同内容多分片互不覆盖
        List<String> contentHashes = new ArrayList<>(accepted.size());
        for (Chunk chunk : accepted) {
            contentHashes.add(chunkIdentity.hashContent(chunk.content()));
        }
        List<Integer> occurrenceNumbers = chunkIdentity.assignOccurrenceNumbers(contentHashes);
        int docVersionNo = resolveDocVersionNo(docId, version);

        List<Object[]> batchArgs = new ArrayList<>(accepted.size());
        for (int i = 0; i < accepted.size(); i++) {
            Chunk chunk = accepted.get(i);
            String contentHash = contentHashes.get(i);
            int occurrenceNo = occurrenceNumbers.get(i);
            batchArgs.add(new Object[]{
                    chunkIdentity.derive(docId, contentHash, occurrenceNo),
                    docId,
                    chunk.content(),
                    chunk.docType(),
                    chunk.headingPath(),
                    chunk.chunkStrategy(),
                    chunk.tenantId(),
                    chunk.bizDomain(),
                    toJson(chunk.permissionTags()),
                    toJson(chunk.aclGroups()),
                    contentHash,
                    occurrenceNo,
                    version,
                    docVersionNo});
        }

        transactionTemplate.executeWithoutResult(status -> jdbcTemplate.batchUpdate("""
                INSERT INTO doc_chunk (chunk_id, doc_id, chunk_text, doc_type, heading_path,
                                       chunk_strategy, tenant_id, biz_domain, permission_tag, acl_group,
                                       content_hash, occurrence_no, vector_indexed, status,
                                       version, doc_version_no)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS JSON), CAST(? AS JSON), ?, ?, 0, 'ACTIVE', ?, ?) AS new
                ON DUPLICATE KEY UPDATE
                    chunk_text = new.chunk_text,
                    doc_type = new.doc_type,
                    heading_path = new.heading_path,
                    chunk_strategy = new.chunk_strategy,
                    tenant_id = new.tenant_id,
                    biz_domain = new.biz_domain,
                    permission_tag = new.permission_tag,
                    acl_group = new.acl_group,
                    -- 重新入库即重新生效：软删后恢复会命中同一内容寻址标识，
                    -- 不复位 status 会留下「文档 ACTIVE、分片 DELETED」的空洞（搜不到而非报错）
                    status = 'ACTIVE',
                    version = new.version,
                    doc_version_no = new.doc_version_no
                """, batchArgs));

        log.info("[ChunkStore] 分片落库完成 docId={} accepted={} rejected={} version={}",
                docId, accepted.size(), rejected.size(), version);
        return new ChunkWriteResult(accepted.size(), rejected);
    }

    /**
     * 文档的生效版本号（展示用），缺失时退化为版本号。
     */
    private int resolveDocVersionNo(String docId, long version) {
        try {
            Integer docVersionNo = jdbcTemplate.queryForObject(
                    "SELECT doc_version_no FROM doc_info WHERE doc_id = ?", Integer.class, docId);
            return docVersionNo == null ? (int) version : docVersionNo;
        } catch (RuntimeException e) {
            return (int) version;
        }
    }

    /**
     * 拒绝原因：明确指出缺哪个字段，便于运营侧定位是配置问题还是代码问题。
     */
    private static String rejectionReason(Chunk chunk) {
        if (chunk.tenantId() == null || chunk.tenantId().isBlank()) {
            return "缺少租户 ID（tenant_id）：该分片无法参与权限过滤，拒绝入库";
        }
        if (chunk.aclGroups().isEmpty()) {
            return "缺少授权组（acl_group）：该分片无法参与权限过滤，拒绝入库";
        }
        return "权限字段不完整，拒绝入库";
    }

    private static String preview(String content) {
        if (content == null) {
            return "";
        }
        return content.length() <= CONTENT_PREVIEW_LENGTH
                ? content
                : content.substring(0, CONTENT_PREVIEW_LENGTH) + "…";
    }

    private String toJson(List<String> values) {
        try {
            return objectMapper.writeValueAsString(values == null ? List.of() : values);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("权限字段序列化失败", e);
        }
    }
}
