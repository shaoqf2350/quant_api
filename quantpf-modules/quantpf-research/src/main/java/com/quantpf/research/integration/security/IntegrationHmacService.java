package com.quantpf.research.integration.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * 入站请求验签（详设 §3.6 的 8 步顺序，本类负责第 2–7 步）。
 *
 * <p>顺序固定，且**先验签后反序列化**：调用方必须先拿到原始 body 字节再调用本类，
 * 解析、重排、重新序列化都会让签名失效。FastAPI/Spring 侧都不要用
 * “先绑定 DTO 再验签”的写法。</p>
 */
@Service
public class IntegrationHmacService {

    private static final Logger LOG = LoggerFactory.getLogger(IntegrationHmacService.class);

    /** 时间窗 ±5 分钟（详设 §4.5）。 */
    private static final Duration CLOCK_SKEW = Duration.ofMinutes(5);

    private final IntegrationKeyService keys;

    private final NonceStore nonces;

    private final Clock clock;

    @Autowired
    public IntegrationHmacService(IntegrationKeyService keys, NonceStore nonces) {
        this(keys, nonces, Clock.systemUTC());
    }

    /** 供单测注入固定时钟。 */
    IntegrationHmacService(IntegrationKeyService keys, NonceStore nonces, Clock clock) {
        this.keys = keys;
        this.nonces = nonces;
        this.clock = clock;
    }

    /**
     * 入站签名头。
     *
     * @param keyId     {@code X-Key-Id}
     * @param timestamp {@code X-Timestamp}，Unix 秒
     * @param nonce     {@code X-Nonce}
     * @param signature {@code X-Signature}，64 位小写 hex
     * @param requestId {@code X-Request-Id}，同时用于 nonce 绑定与错误回显
     */
    public record SignedHeaders(String keyId, String timestamp, String nonce, String signature, String requestId) {
    }

    /**
     * 验签结果。
     *
     * @param key      命中的密钥材料
     * @param signedAt 请求签名时间
     * @param nonce    nonce 原文
     * @param requestId 请求 ID
     * @param replay   是否重复请求（true 表示同 nonce 同 body，可走幂等返回）
     */
    public record Verified(IntegrationKeyService.KeyMaterial key, Instant signedAt, String nonce,
                           String requestId, boolean replay) {
    }

    /**
     * 校验 JSON 请求（五段签名）。
     *
     * @param expected  该路由允许的作用域
     * @param method    HTTP 方法
     * @param path      实际路由，不含 query
     * @param headers   签名头
     * @param rawBody   原始请求体字节
     * @return 验签结果
     */
    public Verified verifyJson(IntegrationChannel expected, String method, String path,
                               SignedHeaders headers, byte[] rawBody) {
        Objects.requireNonNull(rawBody, "rawBody");
        requireHeaders(headers);
        if (!headers.timestamp().matches("[0-9]{10}")) {
            LOG.warn("集成鉴权失败：时间戳格式非法，requestId={}，channel={}", headers.requestId(), expected);
            throw IntegrationAuthException.timestampInvalid();
        }
        Instant signedAt = Instant.ofEpochSecond(Long.parseLong(headers.timestamp()));
        if (Duration.between(signedAt, clock.instant()).abs().compareTo(CLOCK_SKEW) > 0) {
            LOG.warn("集成鉴权失败：时间戳超出 ±5 分钟，requestId={}，偏移={}s",
                headers.requestId(), Duration.between(signedAt, clock.instant()).getSeconds());
            throw IntegrationAuthException.timestampInvalid();
        }
        IntegrationKeyService.KeyMaterial key = keys.require(headers.keyId(), expected);
        String canonical = HmacCanonical.json(method, path, headers.timestamp(), headers.nonce(), rawBody);
        String expectedSignature = HmacCanonical.hmacSha256Hex(key.secret(), canonical);
        if (!HmacCanonical.matches(expectedSignature, headers.signature())) {
            LOG.warn("集成鉴权失败：签名不匹配，keyId={}，channel={}，path={}，requestId={}，bodySha256={}",
                headers.keyId(), expected, path, headers.requestId(), HmacCanonical.sha256Hex(rawBody));
            throw IntegrationAuthException.signatureInvalid();
        }
        NonceStore.Result nonceResult = nonces.check(key, headers.nonce(), headers.requestId(), rawBody, signedAt);
        LOG.info("集成验签通过：keyId={}，channel={}，method={}，path={}，requestId={}，bodyBytes={}，bodySha256={}，replay={}",
            key.keyId(), expected, method, path, headers.requestId(), rawBody.length,
            HmacCanonical.sha256Hex(rawBody), nonceResult == NonceStore.Result.REPLAY_SAME);
        return new Verified(key, signedAt, headers.nonce(), headers.requestId(),
            nonceResult == NonceStore.Result.REPLAY_SAME);
    }

    /**
     * 校验 PS-1 multipart 上传（十二段签名）。
     *
     * @param expected            该路由允许的作用域，固定 {@link IntegrationChannel#TA_PS}
     * @param headers             签名头
     * @param fileBytes           文件原始字节
     * @param pcode               PCode
     * @param tasCode             TASCode
     * @param externalReportId    外部报告 ID
     * @param externalArtifactKey 外部产物键
     * @param artifactVersion     版本字符串
     * @param symbol              证券代码
     * @param market              市场编码
     * @return 验签结果
     */
    public Verified verifyMultipart(IntegrationChannel expected, SignedHeaders headers, byte[] fileBytes,
                                    String pcode, String tasCode, String externalReportId,
                                    String externalArtifactKey, String artifactVersion,
                                    String symbol, String market) {
        Objects.requireNonNull(fileBytes, "fileBytes");
        requireHeaders(headers);
        if (!headers.timestamp().matches("[0-9]{10}")) {
            throw IntegrationAuthException.timestampInvalid();
        }
        Instant signedAt = Instant.ofEpochSecond(Long.parseLong(headers.timestamp()));
        if (Duration.between(signedAt, clock.instant()).abs().compareTo(CLOCK_SKEW) > 0) {
            LOG.warn("PS-1 鉴权失败：时间戳超出 ±5 分钟，requestId={}，偏移={}s",
                headers.requestId(), Duration.between(signedAt, clock.instant()).getSeconds());
            throw IntegrationAuthException.timestampInvalid();
        }
        IntegrationKeyService.KeyMaterial key = keys.require(headers.keyId(), expected);
        String fileSha256 = HmacCanonical.sha256Hex(fileBytes);
        String canonical = HmacCanonical.multipart(headers.timestamp(), headers.nonce(), fileSha256,
            pcode, tasCode, externalReportId, externalArtifactKey, artifactVersion, symbol, market);
        if (!HmacCanonical.matches(HmacCanonical.hmacSha256Hex(key.secret(), canonical), headers.signature())) {
            LOG.warn("PS-1 鉴权失败：签名不匹配，keyId={}，pcode={}，tasCode={}，fileSha256={}，requestId={}",
                headers.keyId(), pcode, tasCode, fileSha256, headers.requestId());
            throw IntegrationAuthException.signatureInvalid();
        }
        // multipart 的 nonce 绑定 requestId 与文件哈希，避免大文件重复上传被判成重放
        NonceStore.Result nonceResult = nonces.check(key, headers.nonce(), headers.requestId(),
            fileSha256.getBytes(StandardCharsets.US_ASCII), signedAt);
        LOG.info("PS-1 验签通过：keyId={}，pcode={}，tasCode={}，artifactVersion={}，fileBytes={}，fileSha256={}，requestId={}，replay={}",
            key.keyId(), pcode, tasCode, artifactVersion, fileBytes.length, fileSha256,
            headers.requestId(), nonceResult == NonceStore.Result.REPLAY_SAME);
        return new Verified(key, signedAt, headers.nonce(), headers.requestId(),
            nonceResult == NonceStore.Result.REPLAY_SAME);
    }

    /**
     * 出站签名（本系统调用 TA-2/TA-3/TA-4 或 Dify 时使用）。
     *
     * @param key       密钥材料
     * @param method    HTTP 方法
     * @param path      目标路由
     * @param timestamp Unix 秒
     * @param nonce     一次性随机串
     * @param body      将要发送的**同一份**字节
     * @return 64 位小写 hex 签名
     */
    public String signOutbound(IntegrationKeyService.KeyMaterial key, String method, String path,
                               String timestamp, String nonce, byte[] body) {
        String canonical = HmacCanonical.json(method, path, timestamp, nonce, body);
        String signature = HmacCanonical.hmacSha256Hex(key.secret(), canonical);
        LOG.debug("出站签名完成：keyId={}，channel={}，method={}，path={}，bodyBytes={}",
            key.keyId(), key.channel(), method, path, body.length);
        return signature;
    }

    /** 六个签名头缺任一即拒绝（详设 §3.6 第 2 步）。 */
    private static void requireHeaders(SignedHeaders headers) {
        if (headers == null || isBlank(headers.keyId()) || isBlank(headers.timestamp())
            || isBlank(headers.nonce()) || isBlank(headers.signature()) || isBlank(headers.requestId())) {
            LOG.warn("集成鉴权失败：签名头缺失");
            throw new IntegrationAuthException("UNAUTHORIZED", 401, "未授权");
        }
        if (!headers.nonce().matches("[A-Za-z0-9_-]{22,128}")) {
            LOG.warn("集成鉴权失败：nonce 格式非法，requestId={}", headers.requestId());
            throw new IntegrationAuthException("UNAUTHORIZED", 401, "未授权");
        }
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
