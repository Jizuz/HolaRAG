package com.holarag.core.sql;

import java.util.StringJoiner;

/**
 * IN 子句占位符生成。
 *
 * <p><b>为什么不能写死 {@code IN (?)}</b>：Spring 的 {@code JdbcTemplate} 在
 * 「{@code IN (?)} + 数组参数」的组合下<b>不会</b>把 SQL 改写成对应数量的占位符——
 * 实测（Spring 6.1 + MySQL Connector/J 8.x）会抛
 * {@code Parameter index out of range (2 > number of parameters, which is 1)}。
 *
 * <p><b>为什么一直没被发现</b>：参数只有 1 个时恰好不报错（1 个占位符、1 个值），
 * 而<b>批量</b>场景才会炸。凡是「按 ID 集合查询」的地方，
 * 单条测试都测不出来——直到线上召回超过一条才炸。
 *
 * <p>正确写法：按数量<b>显式</b>生成 {@code (?, ?, ?)}。
 */
public final class InClause {

    private InClause() {
    }

    /**
     * 生成 n 个占位符的 IN 子句内容（含括号）。
     *
     * @param size 元素个数
     * @return 形如 {@code (?, ?, ?)} 的字符串；size 为 0 时返回 {@code (NULL)}
     *         （保证 SQL 合法且不匹配任何行，而不是变成 {@code IN ()} 语法错误）
     */
    public static String placeholders(int size) {
        if (size <= 0) {
            return "(NULL)";
        }
        StringJoiner joiner = new StringJoiner(", ", "(", ")");
        for (int i = 0; i < size; i++) {
            joiner.add("?");
        }
        return joiner.toString();
    }
}
