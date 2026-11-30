package com.holarag.web.ingest;

/**
 * 写入许可：可见范围与配额判定通过后的凭据。
 *
 * <p><b>许可携带已判定通过的业务域</b>：落库阶段直接用许可里的业务域，
 * 调用方无法在「判定通过」与「实际写入」之间换掉业务域——
 * 那类缝隙一旦出现就是越权写入。
 *
 * @param userId    最终用户
 * @param tenantId  租户（由服务端从身份与授权映射推导，不采信调用方指定）
 * @param bizDomain 已判定在可见范围内的业务域
 */
public record IngestPermit(String userId, String tenantId, String bizDomain) {
}
