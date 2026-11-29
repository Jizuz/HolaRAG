package com.holarag.core.chunking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 分片标识派生测试（TDD 红阶段，任务 4.8）。
 *
 * <p>核心风险：<b>同文档内两段内容完全相同的文本</b>。若标识只由
 * {@code doc_id + content_hash} 派生，两者会碰撞——其中一个分片被覆盖丢失，
 * 检索时该段内容永远召不回来。故标识必须带上 {@code occurrence_no}。
 */
class ChunkIdentityTest {

    private final ChunkIdentity identity = new ChunkIdentity();
    private final String docId = "11111111-1111-1111-1111-111111111111";

    @Test
    @DisplayName("同一文档同一分片重复派生得到相同标识")
    void sameChunkSameIdentity() {
        String contentHash = identity.hashContent("同样的内容");
        String first = identity.derive(docId, contentHash, 0);
        String second = identity.derive(docId, contentHash, 0);

        assertThat(first).isEqualTo(second);
        assertThat(first).hasSize(36);
    }

    @Test
    @DisplayName("同文档内两段相同内容因出现序号不同而得到不同标识")
    void sameContentDifferentOccurrenceYieldsDifferentIds() {
        String contentHash = identity.hashContent("重复出现的内容");

        String first = identity.derive(docId, contentHash, 0);
        String second = identity.derive(docId, contentHash, 1);

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @DisplayName("内容不同得到不同标识")
    void differentContentDifferentId() {
        String first = identity.derive(docId, identity.hashContent("内容甲"), 0);
        String second = identity.derive(docId, identity.hashContent("内容乙"), 0);

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @DisplayName("不同文档的相同内容得到不同标识")
    void differentDocSameContentDifferentId() {
        String contentHash = identity.hashContent("相同内容");

        String first = identity.derive(docId, contentHash, 0);
        String second = identity.derive("22222222-2222-2222-2222-222222222222", contentHash, 0);

        assertThat(first).isNotEqualTo(second);
    }

    @Test
    @DisplayName("标识派生自 UUIDv5，确定性可重现")
    void identityIsUuidV5Deterministic() {
        String contentHash = identity.hashContent("内容");

        String id = identity.derive(docId, contentHash, 0);

        assertThat(id).matches("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
        assertThat(id).isEqualTo(identity.derive(docId, contentHash, 0));
    }

    @Test
    @DisplayName("按内容哈希分组统计出现序号——相同内容的分片序号递增且不重复")
    void occurrenceNumbersGroupedByContentHash() {
        // 三段内容：甲、乙、甲（甲重复）
        List<String> hashes = List.of(
                identity.hashContent("甲"),
                identity.hashContent("乙"),
                identity.hashContent("甲"));

        var occurrences = identity.assignOccurrenceNumbers(hashes);

        assertThat(occurrences).containsExactly(0, 0, 1);
    }

    @Test
    @DisplayName("出现序号统计产出的标识互不相同")
    void occurrenceNumbersPreventCollision() {
        List<String> hashes = List.of(
                identity.hashContent("重复"),
                identity.hashContent("重复"));

        var occurrences = identity.assignOccurrenceNumbers(hashes);
        List<String> ids = new java.util.ArrayList<>();
        for (int i = 0; i < hashes.size(); i++) {
            ids.add(identity.derive(docId, hashes.get(i), occurrences.get(i)));
        }

        assertThat(ids).doesNotHaveDuplicates();
    }
}
