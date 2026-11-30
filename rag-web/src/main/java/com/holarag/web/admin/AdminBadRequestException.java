package com.holarag.web.admin;

/**
 * 管理面请求参数不合法。
 *
 * <p>与「查不到」区分开：参数不对和没查到是两件事，
 * 调用方需要能分清（与检索接口对越界业务域返回 400 的口径一致）。
 */
public class AdminBadRequestException extends RuntimeException {

    public AdminBadRequestException(String message) {
        super(message);
    }
}
