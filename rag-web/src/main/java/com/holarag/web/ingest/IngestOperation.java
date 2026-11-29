package com.holarag.web.ingest;

import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;

/**
 * 解析任务执行入口。
 *
 * <p>抽出接口是为了让「调度」与「解析实现」解耦：
 * 调度侧只关心任务在哪个线程池跑，执行侧只关心怎么解析。
 */
@FunctionalInterface
public interface IngestOperation {

    /**
     * 执行一次入库。
     */
    IngestResult run(IngestRequest request);
}
