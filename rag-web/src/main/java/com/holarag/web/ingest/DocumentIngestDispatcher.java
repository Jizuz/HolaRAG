package com.holarag.web.ingest;

import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;

import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 解析任务调度器：把解析工作投到 {@code ingestExecutor}。
 *
 * <p><b>线程池隔离是这里存在的全部理由</b>（README §7.2 第 3 项）：
 * 解析是重 CPU / 重内存操作，跑在检索线程池上会直接劣化 {@code /retrieve} 的 P99。
 *
 * <p><b>队列满时抛回调用方</b>：由消息侧决定重回 MQ 延迟重投，
 * 而不是静默丢弃任务。
 */
public class DocumentIngestDispatcher {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestDispatcher.class);

    private final ThreadPoolTaskExecutor ingestExecutor;
    private final IngestOperation operation;

    public DocumentIngestDispatcher(ThreadPoolTaskExecutor ingestExecutor, IngestOperation operation) {
        this.ingestExecutor = ingestExecutor;
        this.operation = operation;
    }

    /**
     * 提交解析任务。
     *
     * @return 任务完成 future；解析失败时 future 以异常完成（失败语义由文档状态承载）
     * @throws RejectedExecutionException 队列已满——调用方应让任务重回 MQ 延迟重投
     */
    public CompletableFuture<IngestResult> submit(IngestRequest request) {
        log.info("[IngestDispatcher] 提交解析任务 docId={}", request.docId());
        return CompletableFuture.supplyAsync(() -> operation.run(request), ingestExecutor);
    }
}
