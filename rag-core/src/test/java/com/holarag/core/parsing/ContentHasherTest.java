package com.holarag.core.parsing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 文档级内容指纹测试（TDD 红阶段，任务 2.5）。
 *
 * <p>指纹基于**清洗后**正文计算，因此 Markdown 与纯文本两种形态的同一段内容
 * 必须得到相同指纹（否则同一文档换个格式重传就会被当作新文档）。
 */
class ContentHasherTest {

    private final ContentHasher hasher = new ContentHasher();

    @Test
    @DisplayName("相同正文得到相同指纹")
    void sameContentSameHash() {
        String a = hasher.hash("本文档介绍向量检索的基本原理。");
        String b = hasher.hash("本文档介绍向量检索的基本原理。");

        assertThat(a).isEqualTo(b);
        assertThat(a).hasSize(64);
    }

    @Test
    @DisplayName("不同正文得到不同指纹")
    void differentContentDifferentHash() {
        String a = hasher.hash("第一份文档内容。");
        String b = hasher.hash("第二份文档内容。");

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    @DisplayName("换行差异不影响指纹（基于清洗后正文）")
    void newlineDifferenceDoesNotAffectHash() {
        String a = hasher.hash("第一段。\n\n第二段。");
        String b = hasher.hash("第一段。\n第二段。");

        assertThat(a).isEqualTo(b);
    }

    @Test
    @DisplayName("空正文得到稳定的空内容指纹")
    void emptyContentHasStableHash() {
        assertThat(hasher.hash("")).isEqualTo(hasher.hash(""));
        assertThat(hasher.hash(null)).isEqualTo(hasher.hash(""));
    }
}
