package com.holarag.web.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.holarag.core.keyword.EsIndexManager;
import com.holarag.core.ingest.ChunkLifecycleRepository;
import com.holarag.mq.consumer.PullingMessageConsumer;
import com.holarag.mq.consumer.RocketMqMessagePuller;
import com.holarag.mq.idempotent.JdbcIdempotencyStore;
import com.holarag.mq.producer.MessageSender;
import com.holarag.mq.producer.RocketMqMessageSender;
import com.holarag.mq.tx.JdbcTxLogStore;
import com.holarag.mq.tx.RocketMqTxBrokerGateway;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxLogStore;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.consumer.DocumentChangeConsumer;
import com.holarag.web.consumer.DocumentIndexConsumer;
import com.holarag.web.ingest.ChunkIndexEventPublisher;
import com.holarag.web.ingest.ChunkVectorDeleter;
import com.holarag.web.ingest.ChunkVectorWriter;
import com.holarag.web.ingest.DocumentChangeHandler;
import com.holarag.web.ingest.MqChunkIndexEventPublisher;

import org.apache.rocketmq.client.apis.ClientServiceProvider;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;

/**
 * RocketMQ 装配：事务消息生产端、分片索引消息发送端与两个消费组。
 *
 * <p><b>两个主题、两个消费组</b>：文档变更事件（解析侧）与分片索引事件（索引写入侧）
 * 形状不同，若共用主题，两个消费组会互相「偷」对方形状的消息
 * （同一消费组内消息是负载均衡的，不同消费组各拿一份）。
 */
@Configuration
@EnableConfigurationProperties(MqProperties.class)
public class MqConfig {

    /**
     * RocketMQ 客户端。
     */
    @Bean
    public ClientServiceProvider clientServiceProvider() {
        return ClientServiceProvider.loadService();
    }

    /**
     * 事务日志存储（回查依据）。
     */
    @Bean
    public TxLogStore txLogStore(JdbcTemplate jdbcTemplate) {
        return new JdbcTxLogStore(jdbcTemplate);
    }

    /**
     * 事务消息 Broker 网关。
     */
    @Bean(destroyMethod = "close")
    public TxBrokerGateway txBrokerGateway(MqProperties properties, TxLogStore txLogStore) {
        return new RocketMqTxBrokerGateway(properties.getProxyEndpoint(),
                properties.getTopic(), txLogStore);
    }

    /**
     * 事务消息生产端。
     */
    @Bean
    public TxMessageProducer txMessageProducer(TxBrokerGateway gateway,
                                               MqProperties properties,
                                               ObjectMapper objectMapper) {
        return new TxMessageProducer(gateway, properties.getTopic(), objectMapper);
    }

    /**
     * 普通消息发送端（分片索引事件）。
     */
    @Bean(destroyMethod = "close")
    public MessageSender messageSender(MqProperties properties) {
        return new RocketMqMessageSender(properties.getProxyEndpoint());
    }

    /**
     * 分片索引事件发布。
     */
    @Bean
    public ChunkIndexEventPublisher chunkIndexEventPublisher(MessageSender sender,
                                                             ObjectMapper objectMapper,
                                                             MqProperties properties) {
        return new MqChunkIndexEventPublisher(sender, objectMapper, properties.getIndexTopic());
    }

    /**
     * 文档变更事件消费者（解析侧）。
     */
    @Bean
    public DocumentChangeConsumer documentChangeConsumer(MqProperties properties,
                                                          JdbcTemplate jdbcTemplate,
                                                          ObjectMapper objectMapper,
                                                          DocumentChangeHandler changeHandler) {
        return DocumentChangeConsumer.create(
                properties.getParseConsumerGroup(),
                properties.getTopic(),
                properties.getMaxRetryTimes(),
                new JdbcIdempotencyStore(jdbcTemplate),
                null,
                message -> {
                },
                objectMapper,
                changeHandler);
    }

    /**
     * 文档变更事件的拉取循环。
     */
    @Bean
    public PullingMessageConsumer documentChangePuller(MqProperties properties,
                                                       DocumentChangeConsumer consumer) {
        RocketMqMessagePuller puller = new RocketMqMessagePuller(
                properties.getProxyEndpoint(),
                properties.getTopic(),
                properties.getParseConsumerGroup(),
                "*");
        return new PullingMessageConsumer(
                "document-change",
                puller,
                consumer,
                properties.getBatchMaxMessageNum(),
                Duration.ofSeconds(properties.getInvisibleDurationSeconds()));
    }

    /**
     * 分片索引事件消费者（索引写入侧）。
     */
    @Bean
    public DocumentIndexConsumer documentIndexConsumer(MqProperties properties,
                                                       JdbcTemplate jdbcTemplate,
                                                       ObjectMapper objectMapper,
                                                       EsIndexManager esIndexManager,
                                                       ChunkVectorWriter vectorWriter,
                                                       ChunkVectorDeleter vectorDeleter,
                                                       ChunkLifecycleRepository chunkLifecycleRepository) {
        return DocumentIndexConsumer.create(
                properties.getIndexConsumerGroup(),
                properties.getIndexTopic(),
                properties.getMaxRetryTimes(),
                new JdbcIdempotencyStore(jdbcTemplate),
                null,
                message -> {
                },
                objectMapper,
                esIndexManager,
                vectorWriter,
                vectorDeleter,
                chunkLifecycleRepository);
    }

    /**
     * 分片索引事件的拉取循环。
     */
    @Bean
    public PullingMessageConsumer documentIndexPuller(MqProperties properties,
                                                      DocumentIndexConsumer consumer) {
        RocketMqMessagePuller puller = new RocketMqMessagePuller(
                properties.getProxyEndpoint(),
                properties.getIndexTopic(),
                properties.getIndexConsumerGroup(),
                "*");
        return new PullingMessageConsumer(
                "chunk-index",
                puller,
                consumer,
                properties.getBatchMaxMessageNum(),
                Duration.ofSeconds(properties.getInvisibleDurationSeconds()));
    }
}
