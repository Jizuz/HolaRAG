package com.holarag.web.admin;

/**
 * 管理面错误响应。
 *
 * <p><b>只含错误码与可公开说明</b>：不含堆栈、内部类名、数据库结构与凭证明文
 * （README §7.1.1 的错误响应契约）。
 *
 * @param code    错误码
 * @param message 可公开的说明
 */
public record AdminErrorResponse(String code, String message) {
}
