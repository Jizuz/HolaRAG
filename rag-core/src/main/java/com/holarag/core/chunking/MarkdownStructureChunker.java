package com.holarag.core.chunking;

import com.holarag.core.parsing.ParsedDocument;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Markdown 结构感知分块。
 *
 * <p>按标题层级切分内容，并为每个分片注入其所属标题层级构成的
 * {@code heading_path}——这是分片定位回原文位置的唯一线索（README §2.2）。
 *
 * <p><b>标题栈</b>维护层级：遇到 N 级标题即把栈中 N 级及以上的旧标题替换掉，
 * 路径按 {@code /} 连接层级。跳级（如从 h1 直接到 h3）时补空层级，不报错——
 * 个别畸形标题不应导致整篇解析失败。
 */
public class MarkdownStructureChunker implements Chunker {

    /** 策略名称，落库到 {@code chunk_strategy}。 */
    public static final String STRATEGY_NAME = "markdown-structure";

    /** 支持的文档类型。 */
    public static final String DOC_TYPE = "markdown";

    /** Markdown 标题：# 到 ######。 */
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})\\s+(.+?)\\s*$");

    /** 标题之间的分隔层级。 */
    private static final String PATH_SEPARATOR = "/";

    @Override
    public List<Chunk> split(ParsedDocument document, ChunkerContext context) {
        List<Chunk> chunks = new ArrayList<>();
        if (document == null || document.content() == null || document.content().isBlank()) {
            return chunks;
        }

        String[] lines = document.content().split("\n", -1);
        // 标题栈：下标 = 层级 - 1
        List<String> headingStack = new ArrayList<>();
        StringBuilder buffer = new StringBuilder();
        String currentPath = "";

        for (String line : lines) {
            Matcher matcher = HEADING.matcher(line);
            if (matcher.matches()) {
                // 遇到新标题：先结算上一段内容
                flush(chunks, buffer, currentPath, document, context);
                int level = matcher.group(1).length();
                String title = matcher.group(2).trim();
                // 跳级补空：把栈扩到足够长度
                while (headingStack.size() < level) {
                    headingStack.add("");
                }
                // 替换该层级及以下的旧标题
                while (headingStack.size() > level) {
                    headingStack.remove(headingStack.size() - 1);
                }
                headingStack.set(level - 1, title);
                currentPath = buildPath(headingStack);
            } else {
                if (!line.isBlank()) {
                    if (buffer.length() > 0) {
                        buffer.append('\n');
                    }
                    buffer.append(line);
                } else if (buffer.length() > 0) {
                    // 空行作为段落边界
                    flush(chunks, buffer, currentPath, document, context);
                }
            }
        }
        flush(chunks, buffer, currentPath, document, context);
        return chunks;
    }

    @Override
    public String getSupportDocType() {
        return DOC_TYPE;
    }

    @Override
    public String getStrategyName() {
        return STRATEGY_NAME;
    }

    /**
     * 结算当前缓冲区为一个分片。
     */
    private void flush(List<Chunk> chunks, StringBuilder buffer, String headingPath,
                       ParsedDocument document, ChunkerContext context) {
        if (buffer.length() == 0) {
            return;
        }
        String content = buffer.toString().trim();
        buffer.setLength(0);
        if (content.isEmpty()) {
            return;
        }
        chunks.add(new Chunk(content, STRATEGY_NAME, document.docType(), headingPath,
                context.tenantId(), context.bizDomain(),
                context.permissionTags(), context.aclGroups()));
    }

    /**
     * 由标题栈构建路径：跳过空层级（跳级补位产生的空串）。
     */
    private String buildPath(List<String> headingStack) {
        StringBuilder path = new StringBuilder();
        for (String title : headingStack) {
            if (title == null || title.isEmpty()) {
                continue;
            }
            if (path.length() > 0) {
                path.append(PATH_SEPARATOR);
            }
            path.append(title);
        }
        return path.toString();
    }
}
