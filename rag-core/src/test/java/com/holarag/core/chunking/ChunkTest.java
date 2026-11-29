package com.holarag.core.chunking;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 分片模型层测试（TDD 红阶段，任务 1.3）。
 *
 * <p>两处约束来自 README §2.1 / §2.2：
 * <ul>
 *   <li>分片必须携带完整元数据（含权限字段），否则无法参与权限过滤；</li>
 *   <li>缺 {@code tenant_id} 或 {@code acl_group} 的分片 SHALL 被拒绝入库。</li>
 * </ul>
 */
class ChunkTest {

    @Test
    @DisplayName("元数据齐备的分片可正常构造")
    void completeMetadataIsAccepted() {
        Chunk chunk = new Chunk("正文", "recursive", "md", "1/2", "t1", "tech",
                List.of("public"), List.of("g_rd"));

        assertThat(chunk.content()).isEqualTo("正文");
        assertThat(chunk.chunkStrategy()).isEqualTo("recursive");
        assertThat(chunk.headingPath()).isEqualTo("1/2");
        assertThat(chunk.tenantId()).isEqualTo("t1");
        assertThat(chunk.permissionTags()).containsExactly("public");
        assertThat(chunk.aclGroups()).containsExactly("g_rd");
    }

    @Test
    @DisplayName("缺权限字段的分片被判定为不可入库")
    void missingPermissionFieldsAreRejected() {
        Chunk noTenant = new Chunk("正文", "recursive", "md", "", null, "tech",
                List.of("public"), List.of("g_rd"));
        Chunk noAclGroup = new Chunk("正文", "recursive", "md", "", "t1", "tech",
                List.of("public"), List.of());

        assertThat(noTenant.hasCompletePermissionFields()).isFalse();
        assertThat(noAclGroup.hasCompletePermissionFields()).isFalse();
    }

    @Test
    @DisplayName("元数据齐备的分片判定为可入库")
    void completePermissionFieldsAreAccepted() {
        Chunk chunk = new Chunk("正文", "recursive", "md", "", "t1", "tech",
                List.of("public"), List.of("g_rd"));

        assertThat(chunk.hasCompletePermissionFields()).isTrue();
    }

    @Test
    @DisplayName("空章节路径归一为空串而非 null")
    void nullHeadingPathNormalized() {
        Chunk chunk = new Chunk("正文", "recursive", "md", null, "t1", "tech",
                List.of("public"), List.of("g_rd"));

        assertThat(chunk.headingPath()).isEmpty();
    }

    @Test
    @DisplayName("集合字段为 null 时归一为空列表，不抛异常")
    void nullCollectionsNormalized() {
        assertThatCode(() -> new Chunk("正文", "s", "md", "", "t1", "tech", null, null))
                .doesNotThrowAnyException();
    }
}
