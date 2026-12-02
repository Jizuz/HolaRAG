package com.holarag.web.audit;

import com.holarag.core.auth.GatewayIdentity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * 管理操作审计服务测试（TDD 红阶段，任务 2.1）。
 *
 * <p>三条硬规则：成功要记、<b>被拒也要记</b>、审计写失败不影响操作本身。
 */
class AdminAuditServiceTest {

    @Test
    @DisplayName("成功操作写入一条含操作者/文档/操作类型/结果的记录")
    void successfulOperationIsRecorded() {
        List<AdminAuditRecord> saved = new ArrayList<>();
        AdminAuditService service = new AdminAuditService(saved::add);

        service.record(identity(), new AdminAuditEvent(
                "tenant-1", "hr", "doc-1", "DELETE", "OK", Map.of("version", 2L)));

        assertThat(saved).hasSize(1);
        AdminAuditRecord record = saved.get(0);
        assertThat(record.userId()).isEqualTo("user-1");
        assertThat(record.tenantId()).isEqualTo("tenant-1");
        assertThat(record.bizDomain()).isEqualTo("hr");
        assertThat(record.docId()).isEqualTo("doc-1");
        assertThat(record.operation()).isEqualTo("DELETE");
        assertThat(record.outcome()).isEqualTo("OK");
        assertThat(record.traceId()).isNotBlank();
        assertThat(record.detail()).containsEntry("version", 2L);
    }

    @Test
    @DisplayName("被拒绝的操作同样留痕，结果标明拒绝并带原因")
    void deniedOperationIsRecorded() {
        List<AdminAuditRecord> saved = new ArrayList<>();
        AdminAuditService service = new AdminAuditService(saved::add);

        service.record(identity(), new AdminAuditEvent(
                "tenant-1", null, "doc-1", "DELETE", "DENIED",
                Map.of("reason", "缺少业务域写授权")));

        assertThat(saved).hasSize(1);
        assertThat(saved.get(0).outcome()).isEqualTo("DENIED");
        assertThat(saved.get(0).detail()).containsEntry("reason", "缺少业务域写授权");
    }

    @Test
    @DisplayName("审计写入失败不抛出——旁路，不得成为管理操作的可用性单点")
    void auditFailureDoesNotBreakOperation() {
        AdminAuditService service = new AdminAuditService(record -> {
            throw new IllegalStateException("模拟审计写入失败");
        });

        assertThatCode(() -> service.record(identity(), new AdminAuditEvent(
                "tenant-1", "hr", "doc-1", "RESTORE", "OK", Map.of())))
                .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("身份缺失时不写审计——没有操作者的审计没有意义")
    void missingIdentityIsNotRecorded() {
        List<AdminAuditRecord> saved = new ArrayList<>();
        AdminAuditService service = new AdminAuditService(saved::add);

        service.record(null, new AdminAuditEvent(
                "tenant-1", "hr", "doc-1", "DELETE", "OK", Map.of()));

        assertThat(saved).isEmpty();
    }

    private GatewayIdentity identity() {
        return new GatewayIdentity("user-1", Set.of("kb:hr:write"));
    }
}
