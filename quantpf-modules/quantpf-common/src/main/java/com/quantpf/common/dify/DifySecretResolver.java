package com.quantpf.common.dify;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Dify 密钥引用解析（只支持 {@code env:} 与 {@code file:}，禁止 {@code plain:}）。
 *
 * <p>为什么在本模块：{@code quantpf-common} 不能反向依赖 {@code quantpf-research} 的
 * {@code SecretRefResolver}，故在此提供一个语义一致、依赖更轻的实现；解析失败时异常消息
 * **只带引用名**，不带密钥值。</p>
 *
 * @author QuantPF
 */
public class DifySecretResolver {

    /** 契约下限：密钥不得短于 8 字节（Dify Service Key 实际 28 位以上）。 */
    private static final int MIN_LEN = 8;

    /**
     * 解析引用为明文密钥（仅在内存中使用，禁止落库/落日志）。
     *
     * @param ref {@code env:NAME} 或 {@code file:/path}
     * @return 密钥明文
     */
    public String resolve(String ref) {
        if (ref == null || ref.isBlank()) {
            throw new DifyApiException("密钥引用为空：APP_NOT_CONFIGURED");
        }
        String v = ref.strip();
        if (v.startsWith("plain:")) {
            throw new DifyApiException("禁止明文密钥引用，请改用 env:NAME 或 file:/path");
        }
        String secret;
        if (v.startsWith("env:")) {
            String name = v.substring(4).strip();
            String value = name.isEmpty() ? null : System.getenv(name);
            if (value == null || value.isBlank()) {
                throw new DifyApiException("环境变量不存在：" + name);
            }
            secret = value.strip();
        } else if (v.startsWith("file:")) {
            Path path = Path.of(v.substring(5).strip());
            try {
                secret = Files.readString(path, StandardCharsets.UTF_8).strip();
            } catch (IOException e) {
                throw new DifyApiException("密钥文件不可读：" + path.getFileName());
            }
        } else {
            throw new DifyApiException("不支持的密钥引用形式（只允许 env:/file:）");
        }
        if (secret.length() < MIN_LEN) {
            throw new DifyApiException("密钥长度不足（引用：" + (v.startsWith("env:") ? v : "file:***") + "）");
        }
        return secret;
    }
}
