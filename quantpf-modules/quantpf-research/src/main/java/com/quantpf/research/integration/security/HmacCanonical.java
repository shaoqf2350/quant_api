package com.quantpf.research.integration.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * 签名原文构造与 HMAC 计算（详设 §4.2 JSON 五段、§4.3 multipart 十二段）。
 *
 * <p>三类硬约束，写错任何一条都会 401：</p>
 * <ol>
 *   <li>分隔符固定 {@code \n}，末尾<b>不</b>追加换行；</li>
 *   <li>第五段是 {@code SHA256(原始 body 字节)}，不是重新序列化后的 JSON，也不是 base64；</li>
 *   <li>{@code PATH} 不含 query 与 host，必须与接收端实际路由逐字符一致。</li>
 * </ol>
 *
 * <p>本类不读配置、不碰数据库，只做纯函数计算，便于用固定向量做单测。</p>
 */
public final class HmacCanonical {

    /** 空 body 的 SHA-256；GET 下载等无 body 请求固定使用该值，不得用空串代替。 */
    public static final String EMPTY_BODY_SHA256 =
        "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private HmacCanonical() {
    }

    /**
     * 计算字节数组的 SHA-256 小写 hex。
     *
     * @param bytes 原始字节，不得为 null
     * @return 64 位小写 hex
     */
    public static String sha256Hex(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /**
     * JSON 请求的五段签名原文。
     *
     * @param method    HTTP 方法，内部统一转大写
     * @param path      实际路由，不含 query
     * @param timestamp Unix 秒（10 位）
     * @param nonce     22–128 位 {@code [A-Za-z0-9_-]}
     * @param body      原始请求体字节；无 body 时传空数组，结果自动落到 {@link #EMPTY_BODY_SHA256}
     * @return 以 {@code \n} 连接的签名原文
     */
    public static String json(String method, String path, String timestamp, String nonce, byte[] body) {
        Objects.requireNonNull(body, "body");
        String digest = body.length == 0 ? EMPTY_BODY_SHA256 : sha256Hex(body);
        return String.join("\n",
            segment("method", Objects.requireNonNull(method, "method").toUpperCase()),
            segment("path", path),
            segment("timestamp", timestamp),
            segment("nonce", nonce),
            digest);
    }

    /**
     * PS-1 multipart 上传的十二段签名原文（详设 §4.3）。
     *
     * <p>签的是<b>文件原始字节的哈希</b>加七个表单字段值，不是 multipart 编码后的整包
     * （boundary 每次不同，签整包必然失败）。</p>
     *
     * @param timestamp          Unix 秒
     * @param nonce              一次性随机串
     * @param fileSha256         文件原始字节的 SHA-256 小写 hex
     * @param pcode              19 位 PCode
     * @param tasCode            TA 侧任务码
     * @param externalReportId   外部报告 ID
     * @param externalArtifactKey 外部产物键
     * @param artifactVersion    版本字符串，首版 {@code "1"}
     * @param symbol             证券代码，不带交易所后缀
     * @param market             市场编码，本期 {@code a_share}
     * @return 以 {@code \n} 连接的十二段签名原文
     */
    public static String multipart(String timestamp, String nonce, String fileSha256,
                                   String pcode, String tasCode, String externalReportId,
                                   String externalArtifactKey, String artifactVersion,
                                   String symbol, String market) {
        if (fileSha256 == null || !fileSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("fileSha256 必须是 64 位小写 hex");
        }
        return String.join("\n",
            "POST",
            segment("path", "/api/quant/integration/dify/v1/reports"),
            segment("timestamp", timestamp),
            segment("nonce", nonce),
            fileSha256,
            segment("pcode", pcode),
            segment("tasCode", tasCode),
            segment("externalReportId", externalReportId),
            segment("externalArtifactKey", externalArtifactKey),
            segment("artifactVersion", artifactVersion),
            segment("symbol", symbol),
            segment("market", market));
    }

    /**
     * 用 secret 对签名原文做 HMAC-SHA256。
     *
     * @param secret    secret 的 UTF-8 字节，不得先 hex 解码
     * @param canonical 签名原文
     * @return 64 位小写 hex
     */
    public static String hmacSha256Hex(byte[] secret, String canonical) {
        Objects.requireNonNull(secret, "secret");
        Objects.requireNonNull(canonical, "canonical");
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(secret, HMAC_ALGORITHM));
            return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HMAC-SHA256 不可用", e);
        }
    }

    /**
     * 常量时间比较签名，避免时序侧信道。
     *
     * @param expectedHex 期望值（64 位小写 hex）
     * @param actualHex   实际值
     * @return 完全一致返回 true；长度或字符不合法返回 false
     */
    public static boolean matches(String expectedHex, String actualHex) {
        if (expectedHex == null || actualHex == null
            || !expectedHex.matches("[a-f0-9]{64}") || !actualHex.matches("[a-f0-9]{64}")) {
            return false;
        }
        return MessageDigest.isEqual(
            HexFormat.of().parseHex(expectedHex),
            HexFormat.of().parseHex(actualHex));
    }

    /**
     * 校验单个签名段，禁止空值与换行注入。
     *
     * <p>签名原文按 {@code \n} 拼接，字段里出现换行会让“加一段”和“改一个值”产生歧义，
     * 因此这里直接拒绝，而不是静默裁剪。</p>
     */
    private static String segment(String name, String value) {
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("签名段为空: " + name);
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            throw new IllegalArgumentException("签名段含非法换行: " + name);
        }
        return value;
    }
}
