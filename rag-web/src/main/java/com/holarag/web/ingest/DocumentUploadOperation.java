package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;

/**
 * 上传操作抽象。
 *
 * <p>抽出接口让 HTTP 层只关心「入参 → 结果 / 错误映射」，
 * 校验、落库与投递的编排留在实现侧；测试也可用替身验证错误映射。
 */
public interface DocumentUploadOperation {

    /**
     * 受理一次上传。
     *
     * @param identity 网关注入的身份（不可为 null）
     * @param command  上传参数
     * @return 受理结果
     */
    DocumentUploadResult upload(GatewayIdentity identity, DocumentUploadCommand command);
}
