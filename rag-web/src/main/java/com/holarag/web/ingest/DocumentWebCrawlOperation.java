package com.holarag.web.ingest;

import com.holarag.core.auth.GatewayIdentity;

/**
 * 网页抓取入库操作。
 *
 * <p>抽出接口是为了让 HTTP 层可被独立测试：控制器的职责是<b>映射与错误语义</b>，
 * 抓取与入库的编排不该写在控制器里。
 */
public interface DocumentWebCrawlOperation {

    /**
     * 抓取网页并入库。
     *
     * @param identity 网关注入的身份
     * @param command  抓取指令
     * @return 受理结果
     */
    DocumentUploadResult crawl(GatewayIdentity identity, DocumentCrawlCommand command);
}
