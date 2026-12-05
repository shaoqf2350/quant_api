package com.quantpf.research.integration.security;

/**
 * 集成鉴权失败异常，携带契约错误码与 HTTP 状态（详设 §4.8）。
 *
 * <p>只用于机器接口鉴权链路，不参与业务事务；调用方应把它翻译成统一错误 envelope，
 * 禁止把 secret、签名原文、完整 body 写进 message。</p>
 */
public class IntegrationAuthException extends RuntimeException {

    private final String code;
    private final int status;

    public IntegrationAuthException(String code, int status, String message) {
        super(message);
        this.code = code;
        this.status = status;
    }

    public IntegrationAuthException(String code, int status, String message, Throwable cause) {
        super(message, cause);
        this.code = code;
        this.status = status;
    }

    public String code() {
        return code;
    }

    public int status() {
        return status;
    }

    /** KEY_ID 不存在、已撤销或不在有效窗口。 */
    public static IntegrationAuthException keyUnknown() {
        return new IntegrationAuthException("AUTH_KEY_UNKNOWN", 401, "密钥不可用");
    }

    /** 时间戳超出 ±5 分钟。 */
    public static IntegrationAuthException timestampInvalid() {
        return new IntegrationAuthException("AUTH_TIMESTAMP_INVALID", 401, "时间戳失效");
    }

    /** HMAC 不匹配或请求头缺失。 */
    public static IntegrationAuthException signatureInvalid() {
        return new IntegrationAuthException("AUTH_SIGNATURE_INVALID", 401, "签名错误");
    }

    /** 同一作用域内 nonce 已用于另一请求。 */
    public static IntegrationAuthException nonceReplayed() {
        return new IntegrationAuthException("AUTH_NONCE_REPLAY", 409, "重放拒绝");
    }
}
