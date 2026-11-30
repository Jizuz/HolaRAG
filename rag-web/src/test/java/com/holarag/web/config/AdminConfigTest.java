package com.holarag.web.config;

import com.holarag.core.admin.AdminDocumentRepository;
import com.holarag.core.admin.AdminScopeChecker;
import com.holarag.core.auth.AclRepository;
import com.holarag.core.auth.GatewayIdentityResolver;
import com.holarag.core.auth.UserGroupBinding;
import com.holarag.core.ingest.DocumentMetadataRepository;
import com.holarag.mq.tx.TxBrokerGateway;
import com.holarag.mq.tx.TxMessageProducer;
import com.holarag.web.admin.DocumentAdminController;
import com.holarag.web.admin.DocumentAdminOperation;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.apache.rocketmq.client.apis.message.Message;
import org.apache.rocketmq.client.apis.producer.Transaction;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Collection;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理面 Bean 装配测试（任务 6.3）。
 *
 * <p>装配错误在启动时才会暴露，而启动依赖一整套外部中间件——
 * 用轻量上下文把管理面这一段单独起起来，能在跑通环境之前先挡住依赖漏注。
 */
class AdminConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AdminConfig.class)
            .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()))
            .withBean(GatewayIdentityResolver.class,
                    () -> new GatewayIdentityResolver(new EmptyAclRepository()))
            .withBean(DocumentMetadataRepository.class, () -> new DocumentMetadataRepository(
                    new JdbcTemplate(new DriverManagerDataSource())))
            .withBean(TxMessageProducer.class,
                    () -> new TxMessageProducer(new NoopBrokerGateway(), "test-topic",
                            new ObjectMapper()));

    @Test
    @DisplayName("管理面 Bean 齐备：仓储、授权判定、编排与控制器")
    void adminBeansAreRegistered() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(AdminDocumentRepository.class);
            assertThat(context).hasSingleBean(AdminScopeChecker.class);
            assertThat(context).hasSingleBean(DocumentAdminOperation.class);
            assertThat(context).hasSingleBean(DocumentAdminController.class);
        });
    }

    /** 授权数据替身：无任何绑定。 */
    static final class EmptyAclRepository implements AclRepository {

        @Override
        public List<UserGroupBinding> findUserGroups(String userId) {
            return List.of();
        }

        @Override
        public Set<String> findGroupBizDomains(Collection<String> groupIds) {
            return Set.of();
        }

        @Override
        public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
            return Set.of();
        }
    }

    /** Broker 网关替身：不触碰真实 Broker。 */
    static final class NoopBrokerGateway implements TxBrokerGateway {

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
}
