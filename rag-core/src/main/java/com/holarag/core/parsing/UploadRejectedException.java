package com.holarag.core.parsing;

/**
 * 上传被拒绝。
 *
 * <p>细分拒绝原因，让 HTTP 层能给出<b>可区分</b>的状态码：超限（413）
 * 与类型不支持/伪装（415）需要调用方分别处置，混成一个「400 非法请求」
 * 会让调用方无法针对性提示用户。
 */
public class UploadRejectedException extends ParseException {

    /** 拒绝原因分类。 */
    public enum Kind {
        /** 超过大小上限。 */
        TOO_LARGE,
        /** 类型不在白名单。 */
        UNSUPPORTED_TYPE,
        /** 扩展名与内容特征不符（伪装）。 */
        SPOOFED,
        /** 缺少扩展名且内容无法识别。 */
        UNRECOGNIZABLE
    }

    private final Kind kind;

    public UploadRejectedException(Kind kind, String message) {
        super(ParseException.Reason.REJECTED, message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
