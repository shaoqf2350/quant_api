package com.quantpf.research.integration.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

/**
 * nonce 重放保护（详设 §4.5）。
 *
 * <p>权威判定在 MySQL 唯一键 {@code (environment, provider, service_principal, nonce)}，
 * Redis 只做快速拒绝（本类未引入 Redis，避免在鉴权链路上多一个可能失败的依赖）。</p>
 *
 * <p>语义：</p>
 * <ul>
 *   <li>首次出现 → {@link Result#FRESH}；</li>
 *   <li>同 nonce 且绑定值（requestId/eventId）与原始 body 哈希都一致 → {@link Result#REPLAY_SAME}，
 *       调用方可按“重复请求”返回原结果；</li>
 *   <li>同 nonce 但绑定值或 body 不同 → 抛 {@code AUTH_NONCE_REPLAY}。</li>
 * </ul>
 */
@Service
public class NonceStore {

    private static final Logger LOG = LoggerFactory.getLogger(NonceStore.class);

    private static final String INSERT = """
        INSERT INTO quantpf_research_integration_nonce
            (environment, provider, service_principal, nonce, event_id, raw_body_hash, signed_at)
        VALUES (?, ?, ?, ?, ?, ?, ?)
        ON DUPLICATE KEY UPDATE nonce = quantpf_research_integration_nonce.nonce
        """;

    private static final String SELECT_BOUND = """
        SELECT event_id, raw_body_hash
          FROM quantpf_research_integration_nonce
         WHERE environment = ? AND provider = ? AND service_principal = ? AND nonce = ?
        """;

    private static final String PURGE = """
        DELETE FROM quantpf_research_integration_nonce WHERE signed_at < ?
        """;

    private final JdbcTemplate jdbc;

    public NonceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 校验结果。 */
    public enum Result {
        /** 首次出现，已登记。 */
        FRESH,
        /** 完全相同的重复请求，可按幂等返回原结果。 */
        REPLAY_SAME
    }

    /**
     * 登记并校验 nonce。
     *
     * @param key      已验签通过的密钥材料，提供作用域三元组
     * @param nonce    请求头 {@code X-Nonce}
     * @param binding  绑定值：PS-2 用 {@code eventId}，D0–D25 用 {@code requestId}
     * @param rawBody  原始请求体
     * @param signedAt 请求头 {@code X-Timestamp} 对应的时刻
     * @return {@link Result#FRESH} 或 {@link Result#REPLAY_SAME}
     * @throws IntegrationAuthException 同 nonce 不同绑定或不同 body
     */
    public Result check(IntegrationKeyService.KeyMaterial key, String nonce, String binding,
                        byte[] rawBody, Instant signedAt) {
        String rawHash = HmacCanonical.sha256Hex(rawBody);
        jdbc.update(INSERT,
            key.environment(), key.provider(), key.principal(), nonce, binding, rawHash, utc(signedAt));
        List<Map<String, Object>> rows = jdbc.queryForList(SELECT_BOUND,
            key.environment(), key.provider(), key.principal(), nonce);
        if (rows.isEmpty()) {
            LOG.error("nonce 登记后无法回读：keyId={}，channel={}", key.keyId(), key.channel());
            throw IntegrationAuthException.nonceReplayed();
        }
        Map<String, Object> row = rows.getFirst();
        String storedBinding = String.valueOf(row.get("event_id"));
        String storedHash = String.valueOf(row.get("raw_body_hash"));
        if (storedBinding.equals(binding) && storedHash.equals(rawHash)) {
            LOG.debug("nonce 重复但内容一致，按幂等处理：keyId={}，binding={}", key.keyId(), binding);
            return Result.REPLAY_SAME;
        }
        LOG.warn("nonce 重放被拒绝：keyId={}，channel={}，binding={}", key.keyId(), key.channel(), binding);
        throw IntegrationAuthException.nonceReplayed();
    }

    /**
     * 清理过期 nonce，保留 24 小时（不小于 TA 侧 10 分钟承诺）。
     *
     * @param olderThan 早于该时刻的记录会被删除
     * @return 删除行数
     */
    public int purgeSignedBefore(Instant olderThan) {
        int deleted = jdbc.update(PURGE, utc(olderThan));
        if (deleted > 0) {
            LOG.info("清理过期 nonce 记录 {} 条，界限={}", deleted, olderThan);
        }
        return deleted;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
