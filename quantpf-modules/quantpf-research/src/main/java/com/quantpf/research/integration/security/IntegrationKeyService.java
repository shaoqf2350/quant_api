package com.quantpf.research.integration.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * 集成密钥解析与轮换（详设 §4.4）。
 *
 * <p>权威数据在 {@code quantpf_research_integration_key}：只放 {@code secret_ref}，不放明文。
 * 本地缓存 60 秒，轮换最多 60 秒生效；紧急撤销调用 {@link #invalidate(String)} 立即生效。</p>
 *
 * <p>解析口径：{@code status='ACTIVE'} 且 {@code valid_from <= now < valid_to}。
 * 过渡期两条 KEY 同时 ACTIVE，天然支持双 key 并存。</p>
 */
@Service
public class IntegrationKeyService {

    private static final Logger LOG = LoggerFactory.getLogger(IntegrationKeyService.class);

    private static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

    private static final String SELECT_ACTIVE = """
        SELECT key_id, environment, provider, channel, secret_ref, valid_from, valid_to
          FROM quantpf_research_integration_key
         WHERE key_id = ? AND channel = ? AND status = 'ACTIVE'
           AND valid_from <= UTC_TIMESTAMP(3)
           AND (valid_to IS NULL OR valid_to > UTC_TIMESTAMP(3))
        """;

    private final JdbcTemplate jdbc;

    private final SecretRefResolver secretRefResolver;

    /** 调用方主身份：nonce 作用域的一部分，来自部署配置，不随 KEY 变化。 */
    private final String principal;

    private final Map<String, CachedKey> cache = new ConcurrentHashMap<>();

    public IntegrationKeyService(JdbcTemplate jdbc,
                                 SecretRefResolver secretRefResolver,
                                 @Value("${quantpf.integration.principal:tradingagents}") String principal) {
        this.jdbc = jdbc;
        this.secretRefResolver = secretRefResolver;
        this.principal = principal;
    }

    /**
     * 密钥材料。
     *
     * @param keyId       KEY_ID（公开）
     * @param channel     作用域
     * @param environment 环境，如 {@code test}
     * @param provider    提供方
     * @param principal   调用方主身份
     * @param secret      secret 字节，只在内存中使用
     * @param validFrom   生效时间
     * @param validTo     失效时间，null 表示长期
     */
    public record KeyMaterial(String keyId, IntegrationChannel channel, String environment, String provider,
                              String principal, byte[] secret, Instant validFrom, Instant validTo) {

        @Override
        public String toString() {
            // 防止误把 secret 打进日志
            return "KeyMaterial[keyId=" + keyId + ", channel=" + channel + ", environment=" + environment
                + ", provider=" + provider + ", principal=" + principal + "]";
        }
    }

    /**
     * 按 KEY_ID 与期望作用域取密钥，失败即抛 {@code AUTH_KEY_UNKNOWN}。
     *
     * @param keyId    请求头 {@code X-Key-Id} 的值
     * @param expected 该接口允许的作用域
     * @return 密钥材料
     */
    public KeyMaterial require(String keyId, IntegrationChannel expected) {
        if (keyId == null || !KEY_ID.matcher(keyId).matches()) {
            LOG.warn("集成鉴权失败：KEY_ID 格式非法，channel={}", expected);
            throw IntegrationAuthException.keyUnknown();
        }
        String cacheKey = expected.name() + '|' + keyId;
        CachedKey cached = cache.get(cacheKey);
        if (cached != null && cached.expiresAt().isAfter(Instant.now())) {
            if (cached.material() == null) {
                throw IntegrationAuthException.keyUnknown();
            }
            return cached.material();
        }
        KeyMaterial material = load(keyId, expected);
        cache.put(cacheKey, new CachedKey(material, Instant.now().plus(CACHE_TTL)));
        if (material == null) {
            throw IntegrationAuthException.keyUnknown();
        }
        return material;
    }

    /**
     * 主动失效缓存，用于轮换或泄漏撤销。
     *
     * @param keyId 要失效的 KEY_ID；传 null 清空全部
     */
    public void invalidate(String keyId) {
        if (keyId == null) {
            cache.clear();
            LOG.info("集成密钥缓存已全部失效");
            return;
        }
        cache.keySet().removeIf(key -> key.endsWith('|' + keyId));
        LOG.info("集成密钥缓存已失效：keyId={}", keyId);
    }

    private KeyMaterial load(String keyId, IntegrationChannel expected) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbc.queryForList(SELECT_ACTIVE, keyId, expected.name());
        } catch (RuntimeException e) {
            LOG.error("查询集成密钥失败：keyId={}，channel={}，原因={}", keyId, expected, e.getClass().getSimpleName());
            throw IntegrationAuthException.keyUnknown();
        }
        if (rows.isEmpty()) {
            LOG.warn("集成鉴权失败：KEY_ID 不存在、已撤销或不在有效窗口，keyId={}，channel={}", keyId, expected);
            return null;
        }
        Map<String, Object> row = rows.getFirst();
        String secretRef = asString(row.get("secret_ref"));
        byte[] secret;
        try {
            secret = secretRefResolver.resolve(secretRef);
        } catch (IntegrationAuthException e) {
            LOG.error("集成密钥 secret 解析失败：keyId={}，channel={}", keyId, expected);
            return null;
        }
        KeyMaterial material = new KeyMaterial(
            asString(row.get("key_id")),
            IntegrationChannel.of(asString(row.get("channel"))),
            asString(row.get("environment")),
            asString(row.get("provider")),
            principal,
            secret,
            toInstant(row.get("valid_from")),
            toInstant(row.get("valid_to")));
        LOG.debug("集成密钥命中：keyId={}，channel={}，environment={}，provider={}",
            material.keyId(), material.channel(), material.environment(), material.provider());
        return material;
    }

    private static String asString(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static Instant toInstant(Object value) {
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof java.time.LocalDateTime localDateTime) {
            return localDateTime.toInstant(java.time.ZoneOffset.UTC);
        }
        return null;
    }

    private record CachedKey(KeyMaterial material, Instant expiresAt) {
    }
}
