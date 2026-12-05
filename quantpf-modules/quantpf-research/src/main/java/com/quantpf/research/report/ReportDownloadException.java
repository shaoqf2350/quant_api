package com.quantpf.research.report;

/**
 * PS-1 下载（模式 A）的受控异常（详设 §5.8、IMPL-2.4）。
 *
 * <p>与 {@link ReportUploadException} <b>刻意分开</b>：下载多 {@code 403 FORBIDDEN} 与
 * {@code 404 NOT_FOUND}，没有参数类 400 之外的语义；抽公共父类会动到 4A 已验收的类，
 * 因此两套各管各的。</p>
 */
public class ReportDownloadException extends RuntimeException {

    private final int status;
    private final String code;
    private final boolean retryable;

    public ReportDownloadException(int status, String code, String message, boolean retryable) {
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

    public static ReportDownloadException invalidIdentifier(String message) {
        return new ReportDownloadException(400, "INVALID_IDENTIFIER", message, false);
    }

    public static ReportDownloadException forbidden(String message) {
        return new ReportDownloadException(403, "FORBIDDEN", message, false);
    }

    public static ReportDownloadException notFound(String message) {
        return new ReportDownloadException(404, "NOT_FOUND", message, false);
    }

    public static ReportDownloadException notReady(String message) {
        return new ReportDownloadException(409, "NOT_READY", message, false);
    }

    public static ReportDownloadException storageUnavailable(String message) {
        return new ReportDownloadException(503, "STORAGE_UNAVAILABLE", message, true);
    }
}