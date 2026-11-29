package com.holarag.web.ingest;

import com.holarag.core.ingest.IngestRequest;
import com.holarag.core.ingest.IngestResult;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 解析任务线程归属测试（TDD 红阶段，任务 5.3）。
 *
 * <p>解析必须跑在 {@code ingestExecutor} 上：与在线检索共用线程池时，
 * 一个大文档的解析就能把检索线程占满，{@code /retrieve} 的 P99 直接劣化。
 */
class DocumentIngestDispatcherTest {

    @Test
    @DisplayName("解析任务在 ingestExecutor 线程上执行")
    void parseRunsOnIngestExecutorThreads() throws Exception {
        ThreadPoolTaskExecutor ingestExecutor = new ThreadPoolTaskExecutor();
        ingestExecutor.setCorePoolSize(2);
        ingestExecutor.setMaxPoolSize(2);
        ingestExecutor.setQueueCapacity(10);
        ingestExecutor.setThreadNamePrefix("ingest-");
        ingestExecutor.initialize();

        AtomicReference<String> threadName = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        IngestOperation operation = request -> {
            threadName.set(Thread.currentThread().getName());
            done.countDown();
            return new IngestResult(request.docId(), IngestResult.STATUS_ACTIVE, null, 1);
        };
        DocumentIngestDispatcher dispatcher = new DocumentIngestDispatcher(ingestExecutor, operation);

        try {
            CompletableFuture<IngestResult> future = dispatcher.submit(request("doc-1"));

            assertThat(future.get(5, TimeUnit.SECONDS).status())
                    .isEqualTo(IngestResult.STATUS_ACTIVE);
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(threadName.get()).startsWith("ingest-");
        } finally {
            ingestExecutor.shutdown();
        }
    }

    private IngestRequest request(String docId) {
        return new IngestRequest(docId, 1L, "text", null, null, null);
    }
}
