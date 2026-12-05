package com.quantpf.research.integration.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * secret 引用解析（详设 §4.4）。
 *
 * <p>数据库只存引用，不存明文：</p>
 * <ul>
 *   <li>{@code env:QUANTPF_TA_PS_SECRET} —— 从环境变量读取；</li>
 *   <li>{@code file:/run/secrets/ta_ps} —— 从容器挂载文件读取；</li>
 *   <li>{@code plain:} —— <b>禁止</b>，出现即失败，防止有人把明文写回数据库。</li>
 * </ul>
 *
 * <p>日志只允许出现引用类型与变量名，禁止出现 secret 本身或其哈希。</p>
 */
@Component
public class SecretRefResolver {

    private static final Logger LOG = LoggerFactory.getLogger(SecretRefResolver.class);

    /** 契约下限：secret 不得短于 32 字节（详设 §4.4）。 */
    static final int MIN_SECRET_BYTES = 32;

    /**
     * 解析引用并返回 secret 字节。
     *
     * @param secretRef 形如 {@code env:NAME} 或 {@code file:/path}
     * @return secret 的 UTF-8 字节，长度不小于 32
     * @throws IntegrationAuthException 引用非法、目标不存在或长度不足
     */
    public byte[] resolve(String secretRef) {
        if (secretRef == null || secretRef.isBlank()) {
            throw IntegrationAuthException.keyUnknown();
        }
        String ref = secretRef.strip();
        if (ref.startsWith("plain:")) {
            LOG.error("拒绝加载明文 secret 引用，请改用 env: 或 file: 形式");
            throw IntegrationAuthException.keyUnknown();
        }
        byte[] secret;
        if (ref.startsWith("env:")) {
            String name = ref.substring(4).strip();
            String value = name.isEmpty() ? null : System.getenv(name);
            if (value == null) {
                LOG.error("secret 环境变量不存在：ref=env:{}", name);
                throw IntegrationAuthException.keyUnknown();
            }
            secret = value.getBytes(StandardCharsets.UTF_8);
        } else if (ref.startsWith("file:")) {
            Path path = Path.of(ref.substring(5).strip());
            try {
                secret = Files.readAllBytes(path);
            } catch (IOException | RuntimeException e) {
                LOG.error("secret 文件不可读：ref=file:{}，原因={}", path, e.getClass().getSimpleName());
                throw new IntegrationAuthException("AUTH_KEY_UNKNOWN", 401, "密钥不可用", e);
            }
            secret = stripTrailingNewline(secret);
        } else {
            LOG.error("secret 引用格式非法（必须以 env: 或 file: 开头）");
            throw IntegrationAuthException.keyUnknown();
        }
        if (secret.length < MIN_SECRET_BYTES) {
            LOG.error("secret 长度不足 {} 字节，拒绝使用", MIN_SECRET_BYTES);
            throw IntegrationAuthException.keyUnknown();
        }
        return secret;
    }

    /** 文件末尾的换行多为编辑器自动追加，不属于 secret 本体。 */
    private static byte[] stripTrailingNewline(byte[] raw) {
        int end = raw.length;
        while (end > 0 && (raw[end - 1] == '\n' || raw[end - 1] == '\r')) {
            end--;
        }
        if (end == raw.length) {
            return raw;
        }
        byte[] trimmed = new byte[end];
        System.arraycopy(raw, 0, trimmed, 0, end);
        return trimmed;
    }
}
