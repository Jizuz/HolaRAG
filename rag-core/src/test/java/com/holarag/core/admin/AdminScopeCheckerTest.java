package com.holarag.core.admin;

import com.holarag.core.auth.GatewayIdentity;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 管理面写操作授权判定测试（TDD 红阶段，任务 2.1 / 2.2）。
 *
 * <p>判定口径必须<b>精确到业务域</b>：持有 A 域的写授权不代表能改 B 域的文档。
 * 把「有任一写授权」当成通行证，等于让权限标签的粒度在写路径上失效。
 */
class AdminScopeCheckerTest {

    private final AdminScopeChecker checker = new AdminScopeChecker();

    @Test
    @DisplayName("携带目标业务域的写授权时放行")
    void writeScopeAllows() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:write"));

        assertThat(checker.canWrite(identity, "hr")).isTrue();
    }

    @Test
    @DisplayName("未携带写授权时拒绝")
    void missingWriteScopeRejected() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:read"));

        assertThat(checker.canWrite(identity, "hr")).isFalse();
    }

    @Test
    @DisplayName("只读授权不构成写授权")
    void readScopeIsNotWriteScope() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:read", "kb:hr:list"));

        assertThat(checker.canWrite(identity, "hr")).isFalse();
    }

    @Test
    @DisplayName("其它业务域的写授权不放行")
    void otherDomainWriteScopeRejected() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:secret:write"));

        assertThat(checker.canWrite(identity, "hr")).isFalse();
    }

    @Test
    @DisplayName("多 scope 中命中其一即放行")
    void anyMatchingScopeAllows() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:read", "kb:hr:write"));

        assertThat(checker.canWrite(identity, "hr")).isTrue();
    }

    @Test
    @DisplayName("身份为空时拒绝")
    void nullIdentityRejected() {
        assertThat(checker.canWrite(null, "hr")).isFalse();
    }

    @Test
    @DisplayName("畸形 scope 不构成写授权")
    void malformedScopeRejected() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr", "kbhr:write", "hr:write"));

        assertThat(checker.canWrite(identity, "hr")).isFalse();
    }

    @Test
    @DisplayName("业务域为空时拒绝")
    void blankBizDomainRejected() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:write"));

        assertThat(checker.canWrite(identity, " ")).isFalse();
    }

    @Test
    @DisplayName("通配业务域的写授权覆盖具体业务域")
    void wildcardResourceSegmentCoversSpecificDomain() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:*:write"));

        assertThat(checker.canWrite(identity, "hr")).isTrue();
        assertThat(checker.canWrite(identity, "finance")).isTrue();
    }

    @Test
    @DisplayName("通配业务域的只读授权不构成写授权")
    void wildcardReadScopeIsNotWriteScope() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:*:read"));

        assertThat(checker.canWrite(identity, "hr")).isFalse();
    }

    @Test
    @DisplayName("通配 action 的 scope 覆盖写动作")
    void wildcardActionSegmentCoversWrite() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("kb:hr:*"));

        assertThat(checker.canWrite(identity, "hr")).isTrue();
    }

    @Test
    @DisplayName("通配 domain 的 scope 覆盖目标业务域")
    void wildcardDomainSegmentCoversTarget() {
        GatewayIdentity identity = new GatewayIdentity("u1", Set.of("*:hr:write"));

        assertThat(checker.canWrite(identity, "hr")).isTrue();
    }
}
