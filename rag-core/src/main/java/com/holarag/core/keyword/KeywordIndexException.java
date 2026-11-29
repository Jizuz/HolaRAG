package com.holarag.core.keyword;

/**
 * 关键词索引访问被拒绝（缺必要的过滤条件等）。
 *
 * <p>与「检索不到」区分开：被拒绝是<b>调用方的问题</b>（例如漏传租户条件），
 * 检索不到是正常结果。
 */
public class KeywordIndexException extends IllegalArgumentException {

    public KeywordIndexException(String message) {
        super(message);
    }
}
