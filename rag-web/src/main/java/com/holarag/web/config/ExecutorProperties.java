package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 线程池参数（README §7.2 第 3 项）。
 *
 * <p>在线检索与离线入库<b>物理隔离</b>：参数不同只是表象，
 * 真正的隔离是两个独立的 {@code ThreadPoolExecutor} 实例，
 * 任何一个池被打满都不会影响另一个。
 */
@ConfigurationProperties(prefix = "rag.executor")
public class ExecutorProperties {

    /** 在线检索线程池核心线程数。 */
    private int retrieveCoreSize = 32;

    /** 在线检索线程池最大线程数。 */
    private int retrieveMaxSize = 64;

    /** 在线检索线程池有界队列长度。 */
    private int retrieveQueueCapacity = 200;

    /** 入库线程池核心线程数（解析是重操作，给得少）。 */
    private int ingestCoreSize = 4;

    /** 入库线程池最大线程数。 */
    private int ingestMaxSize = 4;

    /** 入库线程池有界队列长度。 */
    private int ingestQueueCapacity = 1000;

    public int getRetrieveCoreSize() {
        return retrieveCoreSize;
    }

    public void setRetrieveCoreSize(int retrieveCoreSize) {
        this.retrieveCoreSize = retrieveCoreSize;
    }

    public int getRetrieveMaxSize() {
        return retrieveMaxSize;
    }

    public void setRetrieveMaxSize(int retrieveMaxSize) {
        this.retrieveMaxSize = retrieveMaxSize;
    }

    public int getRetrieveQueueCapacity() {
        return retrieveQueueCapacity;
    }

    public void setRetrieveQueueCapacity(int retrieveQueueCapacity) {
        this.retrieveQueueCapacity = retrieveQueueCapacity;
    }

    public int getIngestCoreSize() {
        return ingestCoreSize;
    }

    public void setIngestCoreSize(int ingestCoreSize) {
        this.ingestCoreSize = ingestCoreSize;
    }

    public int getIngestMaxSize() {
        return ingestMaxSize;
    }

    public void setIngestMaxSize(int ingestMaxSize) {
        this.ingestMaxSize = ingestMaxSize;
    }

    public int getIngestQueueCapacity() {
        return ingestQueueCapacity;
    }

    public void setIngestQueueCapacity(int ingestQueueCapacity) {
        this.ingestQueueCapacity = ingestQueueCapacity;
    }
}
