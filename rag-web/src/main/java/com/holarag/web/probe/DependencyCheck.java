package com.holarag.web.probe;

import java.util.function.BooleanSupplier;

/**
 * 单个依赖的连通性检查。
 *
 * @param name   依赖名（如 mysql / elasticsearch）
 * @param probe  探测逻辑，返回 true 表示可用
 */
public record DependencyCheck(String name, BooleanSupplier probe) {
}
