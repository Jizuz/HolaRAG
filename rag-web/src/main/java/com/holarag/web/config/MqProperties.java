package com.holarag.web.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * MqProperties 相关配置。
 */
@ConfigurationProperties(prefix = "rocketmq")
public class MqProperties {

    /** RocketMQ Proxy 端点（gRPC） */
    private String proxyEndpoint = "127.0.0.1:8081";

    /** 文档变更主题 */
    private String topic = "hola_rag_doc_change";

    /** 事务消息 Producer Group（独立） */
    private String txProducerGroup = "hola-rag-tx-producer-group";

    /** 消费组 */
    private String consumerGroup = "hola-rag-ingest-group";

    /** 分片索引主题（与文档变更主题分开，避免两类消息互相偷取） */
    private String indexTopic = "hola_rag_chunk_index";

    /** 文档变更事件的消费组（解析侧） */
    private String parseConsumerGroup = "hola-rag-parse-group";

    /** 分片索引事件的消费组（索引写入侧） */
    private String indexConsumerGroup = "hola-rag-index-group";

    /** 消息不可见时长（秒） */
    private int invisibleDurationSeconds = 30;

    /** 最大重试次数，超限进死信 */
    private int maxRetryTimes = 3;

    /** 批量拉取条数 */
    private int batchMaxMessageNum = 10;

    public String getProxyEndpoint() {
        return proxyEndpoint;
    }

    public void setProxyEndpoint(String proxyEndpoint) {
        this.proxyEndpoint = proxyEndpoint;
    }

    public String getTopic() {
        return topic;
    }

    public void setTopic(String topic) {
        this.topic = topic;
    }

    public String getTxProducerGroup() {
        return txProducerGroup;
    }

    public void setTxProducerGroup(String txProducerGroup) {
        this.txProducerGroup = txProducerGroup;
    }

    public String getConsumerGroup() {
        return consumerGroup;
    }

    public void setConsumerGroup(String consumerGroup) {
        this.consumerGroup = consumerGroup;
    }

    public String getIndexTopic() {
        return indexTopic;
    }

    public void setIndexTopic(String indexTopic) {
        this.indexTopic = indexTopic;
    }

    public String getParseConsumerGroup() {
        return parseConsumerGroup;
    }

    public void setParseConsumerGroup(String parseConsumerGroup) {
        this.parseConsumerGroup = parseConsumerGroup;
    }

    public String getIndexConsumerGroup() {
        return indexConsumerGroup;
    }

    public void setIndexConsumerGroup(String indexConsumerGroup) {
        this.indexConsumerGroup = indexConsumerGroup;
    }

    public int getInvisibleDurationSeconds() {
        return invisibleDurationSeconds;
    }

    public void setInvisibleDurationSeconds(int invisibleDurationSeconds) {
        this.invisibleDurationSeconds = invisibleDurationSeconds;
    }

    public int getMaxRetryTimes() {
        return maxRetryTimes;
    }

    public void setMaxRetryTimes(int maxRetryTimes) {
        this.maxRetryTimes = maxRetryTimes;
    }

    public int getBatchMaxMessageNum() {
        return batchMaxMessageNum;
    }

    public void setBatchMaxMessageNum(int batchMaxMessageNum) {
        this.batchMaxMessageNum = batchMaxMessageNum;
    }

}
