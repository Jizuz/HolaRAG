package com.holarag.web.admin;

import com.holarag.core.admin.AdminDocumentPage;
import com.holarag.core.admin.AdminDocumentQuery;
import com.holarag.core.auth.GatewayIdentity;

/**
 * 知识库管理面操作。
 *
 * <p>抽出接口是为了让 HTTP 层可被独立测试：控制器的职责是<b>映射与错误语义</b>，
 * 编排逻辑（可见范围收窄、授权判定、事务与消息）不该在控制器里写。
 */
public interface DocumentAdminOperation {

    /**
     * 分页查询文档。
     */
    AdminDocumentPage page(GatewayIdentity identity, AdminDocumentQuery query);

    /**
     * 查询文档详情。
     */
    AdminDocumentDetail detail(GatewayIdentity identity, String docId);

    /**
     * 编辑文档元数据。
     */
    AdminActionResult update(GatewayIdentity identity, String docId, AdminDocumentUpdateCommand command);

    /**
     * 软删文档。
     */
    AdminActionResult delete(GatewayIdentity identity, String docId);

    /**
     * 恢复文档。
     */
    AdminActionResult restore(GatewayIdentity identity, String docId);

    /**
     * 重建索引。
     */
    AdminActionResult reindex(GatewayIdentity identity, String docId);
}
