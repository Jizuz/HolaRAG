package com.holarag.web.config;

import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.objectstore.DocumentObjectStore;
import com.holarag.mq.producer.MessageSender;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.ingest.ChunkIndexEventPublisher;
import com.holarag.web.ingest.DocumentIngestController;
import com.holarag.web.ingest.DocumentIngestWriter;
import com.holarag.web.ingest.DocumentTextIngestOperation;
import com.holarag.web.ingest.DocumentWebCrawlOperation;

import com.fasterxml.jackson.databind.ObjectMapper;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.springboot3.bulkhead.autoconfigure.BulkheadAutoConfiguration;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.io.InputStream;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 入库链路装配测试（任务 5.1）。
 *
 * <p><b>为什么不用「启动整个应用」来验证</b>：启动会拉起 MQ 消费者，
 * 而本机 RocketMQ broker 广告的是过期 IP（192.168.1.75，当前主机是 192.168.1.78），
 * 消费者必然启动失败——那是环境问题，不是装配问题。
 * 这里只把入库链路这一段起起来，验证<b>新 Bean 的依赖确实能接上</b>
 * （尤其是抓取舱壁：实例名写错会在这里就炸，而不是等到线上第一次抓取）。
 */
class DocumentIngestConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(BulkheadAutoConfiguration.class))
            .withPropertyValues(
                    "resilience4j.bulkhead.instances.webCrawl.max-concurrent-calls=2")
            .withUserConfiguration(IngestConfig.class)
            .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()))
            .withBean(DocumentObjectStore.class, () -> new StubObjectStore())
            .withBean(TxMessageProducer.class, () -> new TxMessageProducer(
                    new StubBrokerGateway(), "hola_rag_doc_change", new ObjectMapper()))
            .withBean(GatewayIdentityResolver.class,
                    () -> new GatewayIdentityResolver(new StubAclRepository()))
            .withBean(com.holarag.core.auth.AclRepository.class, StubAclRepository::new)
            .withBean(ChunkIndexEventPublisher.class, () -> new StubIndexPublisher())
            .withBean(MqProperties.class, MqProperties::new)
            .withBean(MessageSender.class, () -> new MessageSender() {
                @Override
                public void send(String topic, String tag, String body) {
                }
            })
            .withBean("ingestExecutor", ThreadPoolTaskExecutor.class, () -> {
                ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
                executor.setCorePoolSize(1);
                executor.setMaxPoolSize(1);
                executor.initialize();
                return executor;
            });

    @Test
    @DisplayName("抓取与粘贴入库的 Bean 齐备，且抓取舱壁按配置装配")
    void ingestBeansAreWired() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(DocumentIngestWriter.class);
            assertThat(context).hasSingleBean(DocumentWebCrawlOperation.class);
            assertThat(context).hasSingleBean(DocumentTextIngestOperation.class);
            assertThat(context).hasSingleBean(DocumentIngestController.class);

            Bulkhead bulkhead = context.getBean(Bulkhead.class);
            assertThat(bulkhead.getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(2);
        });
    }

    /** 对象存储替身。 */
    static final class StubObjectStore implements DocumentObjectStore {

        @Override
        public String put(String docId, String fileName, InputStream content, long size,
                          String contentType) {
            return docId + "/" + fileName;
        }

        @Override
        public InputStream open(String objectKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(String objectKey) {
        }

        @Override
        public boolean exists(String objectKey) {
            return true;
        }
    }

    /** Broker 网关替身。 */
    static final class StubBrokerGateway implements TxBrokerGateway {

        @Override
        public Transaction beginTransaction() {
            return null;
        }

        @Override
        public void sendHalfMessage(Message message, Transaction transaction) {
        }

        @Override
        public void commit(Transaction transaction) {
        }

        @Override
        public void rollback(Transaction transaction) {
        }
    }

    /** 授权数据替身。 */
    static final class StubAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of(new UserGroupBinding("group-a", "tenant-1"));
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return Set.of("hr");
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of("tag-a");
        }
    }

    /** 索引事件发布替身。 */
    static final class StubIndexPublisher implements ChunkIndexEventPublisher {

        @Override
        public void publishUpsert(List<com.holarag.web.ingest.ChunkIndexEvent> events) {
        }

        @Override
        public void publishDelete(List<com.holarag.web.ingest.ChunkDeleteEvent> events) {
        }
    }
}
