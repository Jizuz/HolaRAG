package com.holarag.web.audit;

import com.holarag.core.auth.GatewayIdentity;
import com.holarag.core.retrieval.RetrievalOutcome;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 检索审计写入测试（TDD 红阶段）。
 *
 * <p>此前租户恒为 {@code null}，而 {@code audit_query_log.tenant_id} 是非空列——
 * 每次写入都被数据库拒绝，<b>检索审计从来没有真正落过库</b>。
 */
class RetrievalAuditServiceTest {

    @Test
    @DisplayName("写入的审计记录带租户（审计表该列非空）")
    void recordsTenantId() {
        CapturingRepository repository = new CapturingRepository();
        RetrievalAuditService service = new RetrievalAuditService(repository);

        service.record(new GatewayIdentity("user-1", Set.of("kb:hr:read")),
                "chatte", "高血压怎么控制", outcome(), 12L, "tenant-1");

        assertThat(repository.record).isNotNull();
        assertThat(repository.record.tenantId()).isEqualTo("tenant-1");
        assertThat(repository.record.userId()).isEqualTo("user-1");
    }

    @Test
    @DisplayName("租户缺失时兜底为 unknown，不让写入因空值失败")
    void fallsBackWhenTenantMissing() {
        CapturingRepository repository = new CapturingRepository();
        RetrievalAuditService service = new RetrievalAuditService(repository);

        assertThatCode(() -> service.record(new GatewayIdentity("user-1", Set.of()),
                "chatte", "query", outcome(), 5L, null)).doesNotThrowAnyException();

        assertThat(repository.record.tenantId()).isEqualTo("unknown");
    }

    private static RetrievalOutcome outcome() {
        return new RetrievalOutcome(List.of(), List.of(), false, null, 0, 0);
    }

    /** 仓储替身：记录最后一次写入的审计记录。 */
    static final class CapturingRepository implements AuditRepository {

        private AuditRecord record;

        @Override
        public void save(AuditRecord record) {
            this.record = record;
        }
    }
}
