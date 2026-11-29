package com.holarag.core.vector;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 向量合法性校验。
 *
 * <p><b>为什么要校验</b>：Embedding 返回的向量直接写进向量库，任何异常值都会**静默**污染索引——
 * 维度不符会被拒（可见错误），但 NaN、全零、模长异常则可能写进去，
 * 表现为「召回结果莫名变差」而非报错，极难排查（README §7.2 第 5 项）。
 *
 * <p>校验项：
 * <ul>
 *   <li><b>维度</b>：与目标 collection 声明的维度一致；</li>
 *   <li><b>数值合法性</b>：不含 NaN / 无穷值；</li>
 *   <li><b>非全零</b>：全零向量会让余弦相似度变成 NaN；</li>
 *   <li><b>模长</b>：落在合理区间内（过小是退化向量，过大通常是数值爆炸）。</li>
 * </ul>
 */
public class VectorValidator {

    private static final Logger log = LoggerFactory.getLogger(VectorValidator.class);

    /** 模长下限：低于此值视为退化向量。 */
    public static final double MIN_NORM = 1e-6;

    /** 模长上限：高于此值视为数值爆炸。 */
    public static final double MAX_NORM = 1e6;

    /**
     * 校验向量。
     *
     * @param vector    向量
     * @param dimension 期望维度
     * @return 合法返回 null；不合法返回原因
     */
    public String validate(float[] vector, int dimension) {
        if (vector == null || vector.length == 0) {
            return "向量为空";
        }
        if (dimension > 0 && vector.length != dimension) {
            return "维度不符：期望 " + dimension + "，实际 " + vector.length;
        }
        double sumOfSquares = 0;
        for (float value : vector) {
            if (Float.isNaN(value) || Float.isInfinite(value)) {
                return "包含非法数值（NaN 或无穷）";
            }
            sumOfSquares += (double) value * value;
        }
        double norm = Math.sqrt(sumOfSquares);
        if (norm < MIN_NORM) {
            return "向量模长过小（" + norm + "），疑似全零或退化向量";
        }
        if (norm > MAX_NORM) {
            return "向量模长过大（" + norm + "），疑似数值爆炸";
        }
        return null;
    }

    /**
     * 校验并记录告警；合法返回 true。
     */
    public boolean isValid(float[] vector, int dimension, String context) {
        String reason = validate(vector, dimension);
        if (reason != null) {
            log.warn("[VectorValidator] 向量校验不通过 context={} reason={}", context, reason);
            return false;
        }
        return true;
    }
}
