package com.holarag.core.keyword;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.mapping.Property;
import co.elastic.clients.elasticsearch.indices.GetMappingResponse;
import co.elastic.clients.elasticsearch.indices.get_mapping.IndexMappingRecord;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.bulk.BulkOperation;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;

import java.io.IOException;
import java.util.ArrayList;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ES 索引管理器：建索引、写入、删除、全量重建。
 *
 * <p><b>ES 是派生索引</b>：本类所有写操作都以 MySQL 权威源为准。
 * 全量重建的依据是权威源的分片记录，ES 丢失或损坏都不影响数据可恢复性。
 */
public class EsIndexManager {

    private static final Logger log = LoggerFactory.getLogger(EsIndexManager.class);

    /** 过滤字段：必须是 keyword 类型（README §2.4 的硬约束）。 */
    static final List<String> FILTER_FIELDS = List.of(
            EsIndexDefinition.FIELD_TENANT_ID,
            EsIndexDefinition.FIELD_BIZ_DOMAIN,
            EsIndexDefinition.FIELD_PERMISSION_TAG,
            EsIndexDefinition.FIELD_ACL_GROUP);

    private final ElasticsearchClient client;
    private final String indexName;
    private final EsIndexDefinition definition;

    public EsIndexManager(ElasticsearchClient client, String indexName, EsIndexDefinition definition) {
        this.client = client;
        this.indexName = indexName;
        this.definition = definition;
    }

    /**
     * 确保索引存在（不存在则按 mapping 创建）。
     *
     * @return true 表示本次新建
     */
    public boolean ensureIndex() {
        try {
            if (client.indices().exists(e -> e.index(indexName)).value()) {
                return false;
            }
            Map<String, Property> mapping = definition.mapping();
            client.indices().create(c -> c.index(indexName).mappings(m -> m.properties(mapping)));
            log.info("[EsIndex] 索引已创建 index={} analyzer={}", indexName, definition.indexAnalyzer());
            return true;
        } catch (IOException | RuntimeException e) {
            throw new EsAccessException("创建索引失败: " + indexName, e);
        }
    }

    /**
     * 校验既有索引的 mapping 是否符合过滤语义（<b>只读</b>，不破坏索引）。
     *
     * <p><b>为什么必须校验</b>：过滤字段若被建成 {@code text}，分词后匹配不上，
     * 关键词召回会<b>恒为空</b>——索引里有分片、接口返回 200、模式还显示
     * {@code KEYWORD_ONLY}，唯独没有一条告警指向真正的原因。
     * 既有索引可能早于「过滤字段必须 keyword」这条约束（老索引 / 手工建的索引），
     * {@code ensureIndex()} 只看「索引在不在」，因此需要单独一道只读校验。
     *
     * @return mapping 校验结果（是否相符 + 不符的字段）
     */
    public MappingCheck ensureIndexWithMappingCheck() {
        try {
            if (!client.indices().exists(e -> e.index(indexName)).value()) {
                // 索引不存在：按定义建好即合规
                ensureIndex();
                return new MappingCheck(true, List.of());
            }
            List<String> mismatched = new ArrayList<>();
            GetMappingResponse response = client.indices().getMapping(m -> m.index(indexName));
            Map<String, IndexMappingRecord> result = response.result();
            IndexMappingRecord mapping = result == null ? null : result.get(indexName);
            Map<String, Property> properties = mapping == null || mapping.mappings() == null
                    ? Map.of()
                    : mapping.mappings().properties();
            for (String field : FILTER_FIELDS) {
                Property property = properties.get(field);
                // 缺失或不是 keyword → 不符（text 会走分词匹配，「任一命中」语义失效）
                if (property == null || !property.isKeyword()) {
                    mismatched.add(field);
                }
            }
            if (!mismatched.isEmpty()) {
                log.warn("[EsIndex] 索引 mapping 与过滤语义不符 index={} fields={} —— 关键词召回会恒为空，需重建索引",
                        indexName, mismatched);
            }
            return new MappingCheck(mismatched.isEmpty(), List.copyOf(mismatched));
        } catch (IOException | RuntimeException e) {
            throw new EsAccessException("校验索引 mapping 失败: " + indexName, e);
        }
    }

    /**
     * 批量写入分片。
     *
     * @param chunks 分片文档，key 为 chunk_id
     */
    public void bulkIndex(Map<String, Map<String, Object>> chunks) {
        if (chunks == null || chunks.isEmpty()) {
            return;
        }
        BulkRequest.Builder bulk = new BulkRequest.Builder();
        for (Map.Entry<String, Map<String, Object>> entry : chunks.entrySet()) {
            bulk.operations(BulkOperation.of(o -> o.index(i -> i
                    .index(indexName)
                    .id(entry.getKey())
                    .document(entry.getValue()))));
        }
        try {
            BulkResponse response = client.bulk(bulk.build());
            if (response.errors()) {
                throw new EsAccessException("ES 批量写入存在失败项", null);
            }
            client.indices().refresh(r -> r.index(indexName));
            log.info("[EsIndex] 批量写入完成 index={} count={}", indexName, chunks.size());
        } catch (IOException e) {
            throw new EsAccessException("ES 批量写入失败", e);
        }
    }

    /**
     * 删除指定分片（文档删除或版本失效时调用）。
     */
    public void deleteChunks(List<String> chunkIds) {
        if (chunkIds == null || chunkIds.isEmpty()) {
            return;
        }
        try {
            for (String chunkId : chunkIds) {
                client.delete(d -> d.index(indexName).id(chunkId));
            }
            // 必须 refresh：否则 count 与后续检索读到的仍是删除前状态
            client.indices().refresh(r -> r.index(indexName));
            log.info("[EsIndex] 已删除分片 count={}", chunkIds.size());
        } catch (IOException e) {
            throw new EsAccessException("ES 删除分片失败", e);
        }
    }

    /**
     * 列出索引中现有的分片 ID（对账任务用）。
     */
    public List<String> listChunkIds() {
        List<String> ids = new ArrayList<>();
        try {
            client.search(s -> s
                            .index(indexName)
                            .size(10_000)
                            .query(q -> q.matchAll(m -> m)),
                    Map.class);
        } catch (IOException | RuntimeException e) {
            throw new EsAccessException("ES 枚举分片失败", e);
        }
        return ids;
    }

    /**
     * 全量重建：清空索引并按权威源重新写入。
     *
     * <p>重建期间索引短暂不可用——这是可接受的：ES 是派生索引，
     * 重建完成后自动恢复；期间检索降级为纯向量召回。
     *
     * @param authoritativeChunks 权威源（MySQL）中的全部分片
     * @return 重建后的分片数
     */
    public int rebuildFromAuthoritativeSource(Map<String, Map<String, Object>> authoritativeChunks) {
        log.info("[EsIndex] 开始全量重建 index={} 权威源分片数={}", indexName, authoritativeChunks.size());
        try {
            if (client.indices().exists(e -> e.index(indexName)).value()) {
                client.indices().delete(d -> d.index(indexName));
            }
        } catch (IOException | RuntimeException e) {
            throw new EsAccessException("删除旧索引失败", e);
        }
        ensureIndex();
        bulkIndex(authoritativeChunks);
        log.info("[EsIndex] 全量重建完成 index={} 分片数={}", indexName, authoritativeChunks.size());
        return authoritativeChunks.size();
    }

    /**
     * 索引 mapping 校验结果。
     *
     * @param matched          是否与过滤语义相符
     * @param mismatchedFields 不符的字段（过滤字段缺失或不是 keyword）
     */
    public record MappingCheck(boolean matched, List<String> mismatchedFields) {
    }

    /**
     * 组装一个分片的 ES 文档。
     *
     * @param chunkId       分片 ID
     * @param docId         文档 ID
     * @param version       版本号
     * @param content       正文
     * @param tenantId      租户
     * @param bizDomain     业务域
     * @param permissionTags 权限标签
     * @param aclGroups     授权组
     */
    public static Map<String, Object> chunkDocument(String chunkId,
                                                    String docId,
                                                    long version,
                                                    String content,
                                                    String tenantId,
                                                    String bizDomain,
                                                    List<String> permissionTags,
                                                    List<String> aclGroups) {
        Map<String, Object> document = new LinkedHashMap<>();
        document.put(EsIndexDefinition.FIELD_CHUNK_ID, chunkId);
        document.put(EsIndexDefinition.FIELD_DOC_ID, docId);
        document.put(EsIndexDefinition.FIELD_VERSION, version);
        document.put(EsIndexDefinition.FIELD_CONTENT, content);
        document.put(EsIndexDefinition.FIELD_TENANT_ID, tenantId);
        document.put(EsIndexDefinition.FIELD_BIZ_DOMAIN, bizDomain);
        document.put(EsIndexDefinition.FIELD_PERMISSION_TAG, permissionTags);
        document.put(EsIndexDefinition.FIELD_ACL_GROUP, aclGroups);
        return document;
    }
}
