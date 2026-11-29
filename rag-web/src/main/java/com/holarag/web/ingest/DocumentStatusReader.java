package com.holarag.web.ingest;

import java.util.Optional;

/**
 * 文档状态查询。
 */
public interface DocumentStatusReader {

    /**
     * 读取文档状态。
     *
     * @param docId 文档 ID
     * @return 状态；文档不存在时为空
     */
    Optional<DocumentStatus> read(String docId);
}
