package com.holarag.core.admin;

import com.holarag.core.auth.GatewayIdentity;

import java.util.Set;

/**
 * 管理面写操作的功能授权判定。
 *
 * <p><b>读写口径不同，这是刻意的</b>：
 * <ul>
 *   <li><b>读取</b>的范围由授权映射推导（组 → 业务域），scope 只能收窄——
 *       这与既有 {@code GatewayIdentityResolver} 一致，不额外要求读 scope，
 *       否则现有不带 scope 的调用方会全部失去读能力；</li>
 *   <li><b>写入</b>额外要求 {@code kb:{业务域}:write}。写操作改变权威源与索引，
 *       影响面超出「能不能看到」——业务域、权限标签、授权组常常是多人共享的
 *       可见范围，而删除类操作不该由可见性隐含授权。</li>
 * </ul>
 *
 * <p>判定<b>精确到业务域</b>：持有 A 域写授权不代表能改 B 域的文档。
 *
 * <p>scope 形如 {@code kb:{业务域}:{动作}}，与 {@code GatewayIdentityResolver}
 * 的解析口径一致（取最后一个冒号之前的部分为业务域）。
 */
public class AdminScopeChecker {

    /** 功能 scope 前缀。 */
    public static final String SCOPE_PREFIX = "kb:";

    /** 写动作。 */
    public static final String ACTION_WRITE = "write";

    /**
     * 判断身份是否具备目标业务域的写授权。
     *
     * @param identity  网关注入的身份
     * @param bizDomain 目标业务域
     * @return true 表示具备写授权
     */
    public boolean canWrite(GatewayIdentity identity, String bizDomain) {
        if (identity == null || identity.scopes() == null || identity.scopes().isEmpty()) {
            return false;
        }
        if (bizDomain == null || bizDomain.isBlank()) {
            return false;
        }
        String expected = SCOPE_PREFIX + bizDomain.trim() + ":" + ACTION_WRITE;
        return identity.scopes().stream().anyMatch(scope -> matches(scope, expected));
    }

    /**
     * scope 匹配：与 Agent 网关（DubheHub）同一套语义。
     *
     * <p>语法 {@code {domain}:{resource_id}:{action}}，<b>claim 侧任一段可为 {@code *} 通配</b>
     * （网关的 {@code scope_authz.scope_matches} 规则）。两侧必须一致：
     * 同一张令牌既可能被网关判定也可能被引擎判定，规则不同就会出现
     * 「网关放行、引擎拒绝」或反过来的不可解释行为。
     *
     * <p><b>通配只放宽功能授权，不放宽数据权限</b>：即便持有 {@code kb:*:write}，
     * 目标文档的业务域仍须在调用方的可见范围内（由授权映射推导），
     * 两道闸门是「与」的关系。
     *
     * @param claim   令牌携带的 scope
     * @param expected 期望的 scope
     * @return true 表示命中
     */
    static boolean matches(String claim, String expected) {
        if (claim == null || expected == null) {
            return false;
        }
        String[] claimSegments = claim.trim().split(":", -1);
        String[] expectedSegments = expected.split(":", -1);
        if (claimSegments.length != 3 || expectedSegments.length != 3) {
            return false;
        }
        for (int i = 0; i < 3; i++) {
            if (!"*".equals(claimSegments[i]) && !claimSegments[i].equals(expectedSegments[i])) {
                return false;
            }
        }
        return true;
    }

    /**
     * 判定身份是否具备对目标业务域的写授权（供外部复用的显式入口）。
     *
     * @param identity  身份
     * @param bizDomain 业务域
     * @return 是否具备
     */
    public boolean hasWriteScope(GatewayIdentity identity, Set<String> bizDomains) {
        if (bizDomains == null) {
            return false;
        }
        return bizDomains.stream().anyMatch(domain -> canWrite(identity, domain));
    }
}
