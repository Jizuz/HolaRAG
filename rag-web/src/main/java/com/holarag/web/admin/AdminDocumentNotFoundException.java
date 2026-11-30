package com.holarag.web.admin;

/**
 * 文档不存在或对调用方不可见。
 *
 * <p>两者用同一个异常表达：返回 403 等于确认了该文档存在，
 * 对越权探测是信息泄露。
 */
public class AdminDocumentNotFoundException extends RuntimeException {

    public AdminDocumentNotFoundException(String message) {
        super(message);
    }
}
