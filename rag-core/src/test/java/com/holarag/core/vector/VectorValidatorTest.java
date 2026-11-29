package com.holarag.core.vector;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 向量合法性校验测试（TDD 红阶段，任务 3.1）。
 */
class VectorValidatorTest {

    private final VectorValidator validator = new VectorValidator();

    @Test
    @DisplayName("正常向量判定为合法")
    void normalVectorIsValid() {
        assertThat(validator.validate(new float[]{0.1f, 0.2f, 0.3f}, 3)).isNull();
    }

    @Test
    @DisplayName("维度不符判定为不合法")
    void dimensionMismatchIsInvalid() {
        assertThat(validator.validate(new float[]{0.1f, 0.2f}, 3)).contains("维度不符");
    }

    @Test
    @DisplayName("含 NaN 或无穷值判定为不合法")
    void nonFiniteValueIsInvalid() {
        assertThat(validator.validate(new float[]{0.1f, Float.NaN}, 2)).contains("非法数值");
        assertThat(validator.validate(new float[]{0.1f, Float.POSITIVE_INFINITY}, 2))
                .contains("非法数值");
    }

    @Test
    @DisplayName("全零向量判定为不合法")
    void allZeroVectorIsInvalid() {
        assertThat(validator.validate(new float[]{0f, 0f, 0f}, 3)).contains("模长过小");
    }

    @Test
    @DisplayName("模长异常（数值爆炸）判定为不合法")
    void explodingNormIsInvalid() {
        assertThat(validator.validate(new float[]{1e30f, 1e30f}, 2)).contains("模长过大");
    }

    @Test
    @DisplayName("空向量判定为不合法")
    void emptyVectorIsInvalid() {
        assertThat(validator.validate(new float[0], 0)).contains("为空");
    }

    @Test
    @DisplayName("合法返回 true，不合法返回 false 并告警")
    void isValidReflectsTheOutcome() {
        assertThat(validator.isValid(new float[]{0.1f, 0.2f}, 2, "test")).isTrue();
        assertThat(validator.isValid(new float[]{0.1f}, 2, "test")).isFalse();
    }
}
