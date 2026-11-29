package com.holarag.core.retrieval;

import com.holarag.core.auth.Visibility;

/**
 * 检索操作抽象。
 *
 * <p>抽出接口让 HTTP 层只关心「入参 → 结果 / 错误映射」，
 * 回表校验与降级编排留在实现侧；测试也可用替身验证接口行为。
 */
public interface RetrievalOperation {

    /**
     * 执行一次检索。
     *
     * @param query      查询词
     * @param topK       返回条数上限
     * @param visibility 服务端解析出的可见范围
     */
    RetrievalOutcome retrieve(String query, int topK, Visibility visibility);
}
