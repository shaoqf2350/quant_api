package com.quantpf.research.ta.ops;

import com.quantpf.research.integration.security.IntegrationChannel;
import com.quantpf.research.integration.security.IntegrationHmacService;
import com.quantpf.research.integration.security.IntegrationKeyService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;

/**
 * TA-2/3/4 出站 HTTP（PS_TA 作用域 HMAC）。
 *
 * <p><b>签名与发送必须用同一份字节</b>：先序列化 → 对同一 {@code byte[]} 签名 → 原样发送。
 * 不重试（与阶段 2 一致，重试由调用方决定）。响应上限 256 KiB，超限按 UNAVAILABLE。</p>
 *
 * <p>签名复用阶段 1：{@link IntegrationKeyService#require} + {@link IntegrationHmacService#signOutbound}，
 * 不新建 signer。</p>
 */
@Component
public class TaHttpClient {

    private static final Logger LOG = LoggerFactory.getLogger(TaHttpClient.class);

    /** TA-2 查询路径（不含 query 参数）。 */
    public static final String PATH_QUERY = "/api/dify/tasks/query";

    /** 响应体上限 256 KiB。 */
    static final int MAX_BYTES = 256 * 1024;

    private final TaOpsProperties properties;
    private final IntegrationKeyService keys;
    private final IntegrationHmacService hmac;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    public TaHttpClient(TaOpsProperties properties, IntegrationKeyService keys, IntegrationHmacService hmac) {
        this(properties, keys, hmac, HttpClient.newBuilder()
            .connectTimeout(properties.getConnectTimeout()).build());
    }

    /** 供测试注入替身。 */
    TaHttpClient(TaOpsProperties properties, IntegrationKeyService keys, IntegrationHmacService hmac,
                 HttpClient http) {
        this.properties = properties;
        this.keys = keys;
        this.hmac = hmac;
        this.http = http;
    }

    /**
     * 发送已序列化的 JSON 字节并解析响应。
     *
     * @param path      目标路径（固定常量之一）
     * @param body      请求体字节（签名与发送同一份）
     * @param requestId 请求 ID
     * @return 响应根节点
     */
    /**
     * 便捷重载：使用配置里的默认读超时。
     *
     * @param path      目标路径
     * @param body      请求体字节
     * @param requestId 请求 ID
     * @return 响应根节点
     */
    public JsonNode post(String path, byte[] body, String requestId) {
        return post(path, body, requestId, null);
    }

    public JsonNode post(String path, byte[] body, String requestId, java.time.Duration timeout) {
        if (!properties.usable()) {
            throw TaOpsException.unavailable("TA 出站未配置");
        }
        String timestamp = Long.toString(Instant.now().getEpochSecond());
        String nonce = nonce();
        var key = keys.require(properties.getKeyId(), IntegrationChannel.PS_TA);
        String signature = hmac.signOutbound(key, "POST", path, timestamp, nonce, body);
        String base = properties.getBaseUrl().endsWith("/")
            ? properties.getBaseUrl().substring(0, properties.getBaseUrl().length() - 1)
            : properties.getBaseUrl();
        LOG.info("TA 出站：requestId={}，path={}，keyId={}，bodyBytes={}，timestamp={}", requestId, path,
            properties.getKeyId(), body.length, timestamp);
        HttpRequest request = HttpRequest.newBuilder(URI.create(base + path))
            .timeout(timeout == null ? properties.getReadTimeout() : timeout)
            .header("Content-Type", "application/json")
            .header("X-Key-Id", properties.getKeyId())
            .header("X-Timestamp", timestamp)
            .header("X-Nonce", nonce)
            .header("X-Signature", signature)
            .header("X-Request-Id", requestId == null || requestId.isBlank() ? "ops-" + nonce : requestId)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body))
            .build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (IOException ex) {
            LOG.warn("TA 出站 I/O 失败：requestId={}，path={}，error={}", requestId, path,
                ex.getClass().getSimpleName());
            throw TaOpsException.unavailable("TA 暂不可达");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw TaOpsException.unavailable("TA 调用被中断");
        }
        byte[] received = response.body();
        if (received != null && received.length > MAX_BYTES) {
            LOG.warn("TA 响应超限：requestId={}，bytes={}", requestId, received.length);
            throw TaOpsException.unavailable("TA 响应超过 256 KiB");
        }
        int status = response.statusCode();
        LOG.info("TA 入站：requestId={}，httpStatus={}，bytes={}", requestId, status,
            received == null ? 0 : received.length);
        if (status >= 200 && status < 300) {
            try {
                return json.readTree(new String(received, StandardCharsets.UTF_8));
            } catch (RuntimeException ex) {
                throw TaOpsException.unavailable("TA 响应不是合法 JSON");
            }
        }
        if (status == 400 || status == 401 || status == 404 || status == 409) {
            throw switch (status) {
                case 400 -> TaOpsException.invalidParam();
                case 401 -> TaOpsException.unauthorized();
                case 404 -> TaOpsException.pcodeNotFound();
                default -> TaOpsException.symbolNotInTask();
            };
        }
        throw TaOpsException.unavailable("TA 返回 " + status);
    }

    /** 32 位 nonce（契约要求 22–128 位，UUID 去连字符固定 32 位）。 */
    static String nonce() {
        return java.util.UUID.randomUUID().toString().replace("-", "");
    }
}