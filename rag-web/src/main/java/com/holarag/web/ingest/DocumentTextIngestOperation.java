package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;

/**
 * 粘贴文本入库操作。
 */
public interface DocumentTextIngestOperation {

    /**
     * 粘贴文本入库。
     *
     * @param identity 网关注入的身份
     * @param command  粘贴指令
     * @return 受理结果
     */
    DocumentUploadResult ingest(GatewayIdentity identity, DocumentTextCommand command);
}
