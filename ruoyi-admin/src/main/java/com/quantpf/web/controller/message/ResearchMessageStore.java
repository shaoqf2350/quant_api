package com.quantpf.web.controller.message;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

/** SQL specific to V1_22_0. Public reads use an immutable projection, not the working copy. */
@Repository
@RequiredArgsConstructor
class ResearchMessageStore {
    private final JdbcTemplate jdbc;

    // This slice only publishes/reuses self-authored manual content. Sourced/AI material needs a
    // separate display entitlement and revocation policy; do not expose it using frozen flags alone.
    static final String PUBLIC_JOIN = """
         FROM quantpf_research_message m JOIN quantpf_research_message_version v
           ON v.message_id=m.pk_id AND v.version_no=m.published_version_no
        WHERE m.del_flag=0 AND m.status<>'WITHDRAWN'
          AND (m.withdrawn_at IS NULL OR v.published_at>m.withdrawn_at)
          AND v.available_at<=UTC_TIMESTAMP(3) AND v.validation_state='PASSED'
          AND v.payload_schema_version='qpf.message.v1'
        """;
    /** 人工自有内容条件（历史行为，保持不变）。 */
    static final String PUBLIC_MANUAL_COND = """
           AND v.origin_type='MANUAL'
          AND JSON_UNQUOTE(JSON_EXTRACT(v.full_payload,'$.metadata.authorizationStatus'))='AUTHORIZED'
          AND JSON_UNQUOTE(JSON_EXTRACT(v.full_payload,'$.classification.factOrOpinion'))='MANUAL_EDITORIAL'
          AND NOT EXISTS (SELECT 1 FROM quantpf_research_message_ref r WHERE r.message_version_id=v.pk_id
                           AND (r.source_id IS NOT NULL OR r.material_snapshot_id IS NOT NULL))
        """;
    /**
     * 来源公告条件（设计 §4.2）：只放行公告类、来源型、已发布版本；
     * 是否启用由 Service 按 display 开关 + 来源策略决定，SQL 本身不判断许可。
     */
    static final String PUBLIC_SOURCE_COND = """
           AND v.origin_type='SOURCE' AND m.msg_type='announcements'
        """;
    static final String PUBLIC_FROM = PUBLIC_JOIN + PUBLIC_MANUAL_COND;
    /** 人工 + 来源（仅当展示开关与来源策略都允许时使用）。 */
    static final String PUBLIC_WITH_SOURCE_FROM = PUBLIC_JOIN
        + " AND ( (1=1" + PUBLIC_MANUAL_COND + ") OR (1=1" + PUBLIC_SOURCE_COND + ") ) "; 
    static final String EDITABLE = "m.origin_type='MANUAL' AND m.source_id IS NULL AND m.raw_snapshot_id IS NULL AND m.source_url IS NULL";
    static final String WORKING_FROM = " FROM quantpf_research_message m WHERE m.del_flag=0 ";

    static String jsonField(String field) {
        return "NULLIF(JSON_UNQUOTE(JSON_EXTRACT(v.full_payload,'$.metadata." + field + "')), 'null')";
    }

    List<Map<String, Object>> query(String sql, MapSqlParameterSource params) {
        return new NamedParameterJdbcTemplate(jdbc).queryForList(sql, params);
    }

    int update(String sql, MapSqlParameterSource params) {
        return new NamedParameterJdbcTemplate(jdbc).update(sql, params);
    }

    int update(String sql, Object... args) { return jdbc.update(sql, args); }

    List<Map<String, Object>> query(String sql, Object... args) { return jdbc.queryForList(sql, args); }

    Map<String, Object> one(String sql, Object... args) {
        var records = query(sql, args);
        return records.size() == 1 ? records.getFirst() : null;
    }
}
