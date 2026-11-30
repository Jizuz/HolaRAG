package com.holarag.core.ingest;

/**
 * 文档操作与当前状态冲突。
 *
 * <p>典型场景：
 * <ul>
 *   <li>版本号与权威源不符——并发管理操作，后者不能覆盖前者；</li>
 *   <li>状态前置条件不满足——对未删除的文档执行恢复。</li>
 * </ul>
 *
 * <p>这类失败<b>不是服务端错误</b>，而是调用方的请求与当前状态不符，
 * 因此单独成类，HTTP 层据此返回 409 而不是 500。
 */
public class DocumentOperationConflictException extends RuntimeException {

    /**
     * 构造冲突异常。
     *
     * @param message 冲突说明
     */
    public DocumentOperationConflictException(String message) {
        super(message);
    }
}
