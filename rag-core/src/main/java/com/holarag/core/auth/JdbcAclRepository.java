package com.holarag.core.auth;

import com.holarag.core.sql.InClause;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.jdbc.core.JdbcTemplate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 基于 MySQL 的授权数据读取实现。
 *
 * <p>只读 {@code acl_user_group} 与 {@code acl_group}，不做任何写操作——
 * 授权关系由管理端维护，RAG 应用只消费。
 */
public class JdbcAclRepository implements AclRepository {

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public JdbcAclRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<UserGroupBinding> findUserGroups(String userId) {
        return jdbcTemplate.query("""
                SELECT group_id, tenant_id
                FROM acl_user_group
                WHERE user_id = ? AND enabled = 1
                """,
                (rs, rowNum) -> new UserGroupBinding(rs.getString("group_id"),
                        rs.getString("tenant_id")),
                userId);
    }

    @Override
    public Set<String> findGroupBizDomains(Collection<String> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Set.of();
        }
        Set<String> domains = new LinkedHashSet<>();
        // 占位符按数量显式生成：JdbcTemplate 不会把 IN (?) 改写成多个占位符（见 InClause）
        jdbcTemplate.query("""
                SELECT DISTINCT biz_domain
                FROM acl_group
                WHERE enabled = 1 AND biz_domain IS NOT NULL AND group_id IN """
                        + InClause.placeholders(groupIds.size()),
                rs -> {
                    String domain = rs.getString("biz_domain");
                    if (domain != null && !domain.isBlank()) {
                        domains.add(domain);
                    }
                },
                groupIds.toArray());
        return domains;
    }

    @Override
    public Set<String> findGroupPermissionTags(Collection<String> groupIds) {
        if (groupIds == null || groupIds.isEmpty()) {
            return Set.of();
        }
        Set<String> tags = new LinkedHashSet<>();
        List<String> rawTags = jdbcTemplate.queryForList("""
                SELECT permission_tag
                FROM acl_group
                WHERE enabled = 1 AND permission_tag IS NOT NULL AND group_id IN """
                        + InClause.placeholders(groupIds.size()),
                String.class,
                groupIds.toArray());
        for (String raw : rawTags) {
            tags.addAll(parseTags(raw));
        }
        return tags;
    }

    /**
     * 解析 JSON 数组形式的权限标签；解析失败按空处理（不让脏数据放大权限）。
     */
    private List<String> parseTags(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(raw, new TypeReference<List<String>>() {
            });
        } catch (Exception e) {
            log.warn("[AclRepository] 权限标签解析失败，按空处理: {}", raw);
            return new ArrayList<>();
        }
    }

    private static final Logger log = LoggerFactory.getLogger(JdbcAclRepository.class);
}
