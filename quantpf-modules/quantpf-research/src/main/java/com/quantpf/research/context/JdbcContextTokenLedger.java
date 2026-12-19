package com.quantpf.research.context;

import cn.hutool.core.lang.Snowflake;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 台账 JDBC 实现：表 {@code quantpf_research_context_renewal}（迁移 V1_60_0）。
 *
 * <p>约束：同一 PCode 24 小时内 RENEW 次数 ≤ 3（应用层 + 本表统计）；续签成功时把该 PCode
 * 全部旧 jti 置 revoked=1。</p>
 */
@Component
public class JdbcContextTokenLedger implements ContextTokenLedger {

    private final JdbcTemplate jdbc;
    private final Snowflake snowflake;

    public JdbcContextTokenLedger(JdbcTemplate jdbc, Snowflake snowflake) {
        this.jdbc = jdbc;
        this.snowflake = snowflake;
    }

    @Override
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        // 台账上线前签发的旧凭证没有行：无行 = 未作废（不得 queryForObject 抛 EmptyResultDataAccessException）
        var rows = jdbc.queryForList(
            "SELECT revoked FROM quantpf_research_context_renewal WHERE jti=? LIMIT 1", jti);
        if (rows.isEmpty()) {
            return false;
        }
        Object v = rows.get(0).get("revoked");
        return v instanceof Number n && n.intValue() != 0;
    }

    @Override
    public void record(String pCode, String grantId, String environment, String asOf, String analysisDate,
                       String jti, Instant expiresAt, String kind) {
        jdbc.update("""
            INSERT INTO quantpf_research_context_renewal
              (pk_id,p_code,grant_id,environment,as_of,analysis_date,jti,kind,expires_at,revoked,create_time)
            VALUES(?,?,?,?,?,?,?,?,?,0,UTC_TIMESTAMP(3))
            """, snowflake.nextId(), pCode, grantId, environment, asOf, analysisDate, jti, kind,
            LocalDateTime.ofInstant(expiresAt, ZoneOffset.UTC));
    }

    @Override
    public int countRenewals(String pCode, Instant since) {
        Integer n = jdbc.queryForObject("""
            SELECT COUNT(*) FROM quantpf_research_context_renewal
             WHERE p_code=? AND kind='RENEW' AND create_time >= ?
            """, Integer.class, pCode, LocalDateTime.ofInstant(since, ZoneOffset.UTC));
        return n == null ? 0 : n;
    }

    @Override
    public int revokeAll(String pCode) {
        return jdbc.update(
            "UPDATE quantpf_research_context_renewal SET revoked=1 WHERE p_code=? AND revoked=0", pCode);
    }
}
