package com.quantpf.research.ta.ops;

/**
 * TA-2/3/4 出站受控异常（详设 §5.4 错误码）。
 *
 * <p>与入站的 {@code IntegrationAuthException} 分开：这里是我方调 TA 的失败，
 * 需要把 TA 的 HTTP 状态翻成契约分类。</p>
 */
public class TaOpsException extends RuntimeException {

    private final int status;
    private final String code;
    private final boolean retryable;

    public TaOpsException(int status, String code, String message, boolean retryable) {
        super(message);
        this.status = status;
        this.code = code;
        this.retryable = retryable;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public boolean retryable() {
        return retryable;
    }

    public static TaOpsException invalidParam() {
        return new TaOpsException(400, "INVALID_PARAM", "TA 判定入参非法", false);
    }

    public static TaOpsException unauthorized() {
        return new TaOpsException(401, "UNAUTHORIZED", "TA 验签未通过", false);
    }

    public static TaOpsException pcodeNotFound() {
        return new TaOpsException(404, "PCODE_NOT_FOUND", "TA 侧无该 PCode", false);
    }

    public static TaOpsException symbolNotInTask() {
        return new TaOpsException(409, "SYMBOL_NOT_IN_TASK", "TA 侧该任务不含此标的", false);
    }

    public static TaOpsException unavailable(String message) {
        return new TaOpsException(503, "UNAVAILABLE", message, true);
    }
}