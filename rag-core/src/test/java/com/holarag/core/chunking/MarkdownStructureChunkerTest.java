package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Markdown 结构感知分块测试（TDD 红阶段，任务 4.3）。
 *
 * <p>核心行为：为每个分片注入其所属标题层级构成的 {@code heading_path}，
 * 使分片能定位回原文位置（README §2.2）。
 */
class MarkdownStructureChunkerTest {

    private final MarkdownStructureChunker chunker = new MarkdownStructureChunker();

    @Test
    @DisplayName("分片携带父级标题路径")
    void injectsHeadingPath() {
        String md = """
                # 一级标题
                ## 二级标题
                二级标题下的正文内容。
                """;

        List<Chunk> chunks = chunker.split(document(md), context());

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).headingPath()).contains("一级标题").contains("二级标题");
    }

    @Test
    @DisplayName("不同层级标题下的分片路径不同")
    void differentSectionsHaveDifferentPaths() {
        String md = """
                # 指南
                ## 安装
                安装步骤正文。
                ## 使用
                使用步骤正文。
                """;

        List<Chunk> chunks = chunker.split(document(md), context());

        assertThat(chunks).hasSizeGreaterThanOrEqualTo(2);
        String pathOfInstall = chunks.stream()
                .filter(c -> c.content().contains("安装步骤正文。"))
                .findFirst().orElseThrow().headingPath();
        String pathOfUsage = chunks.stream()
                .filter(c -> c.content().contains("使用步骤正文。"))
                .findFirst().orElseThrow().headingPath();
        assertThat(pathOfInstall).isNotEqualTo(pathOfUsage);
        assertThat(pathOfInstall).contains("安装");
        assertThat(pathOfUsage).contains("使用");
    }

    @Test
    @DisplayName("标题路径按层级递进：子章节路径包含父级")
    void childPathIncludesParent() {
        String md = """
                # 父级
                ## 子级
                子级正文。
                """;

        List<Chunk> chunks = chunker.split(document(md), context());

        assertThat(chunks.get(0).headingPath()).contains("父级").contains("子级");
    }

    @Test
    @DisplayName("无标题的 Markdown 也能切分，路径为空")
    void markdownWithoutHeadingsStillSplits() {
        List<Chunk> chunks = chunker.split(document("没有任何标题的正文段落。"), context());

        assertThat(chunks).isNotEmpty();
        assertThat(chunks.get(0).headingPath()).isEmpty();
    }

    @Test
    @DisplayName("分片携带策略名、租户与权限字段")
    void carriesStrategyAndPermissionFields() {
        List<Chunk> chunks = chunker.split(document("# 标题\n正文。"), context());

        Chunk chunk = chunks.get(0);
        assertThat(chunk.chunkStrategy()).isEqualTo("markdown-structure");
        assertThat(chunk.tenantId()).isEqualTo("t1");
        assertThat(chunk.bizDomain()).isEqualTo("tech");
        assertThat(chunk.permissionTags()).containsExactly("public");
        assertThat(chunk.aclGroups()).containsExactly("g_rd");
        assertThat(chunk.hasCompletePermissionFields()).isTrue();
    }

    @Test
    @DisplayName("空文档产出空分片列表")
    void emptyDocumentYieldsNoChunks() {
        assertThat(chunker.split(document("   \n  "), context())).isEmpty();
    }

    private static ParsedDocument document(String content) {
        return new ParsedDocument("markdown", content, Map.of(), ParsedDocument.SourceType.FILE);
    }

    private static ChunkerContext context() {
        return new ChunkerContext("t1", "tech", List.of("public"), List.of("g_rd"),
                500, 50, 100);
    }
}
