package com.quantpf.research.report;

/**
 * PS-1 报告上传的受控异常（详设 §5.7 第 7 条错误码）。
 *
 * <p>携带契约错误码与对应 HTTP 状态；由 web 层 {@code IntegrationErrorWriter} 翻译成
 * {@code {"ok":false,"error":{...}}}，不经过本系统通用的 {@code R} 包装（机器接口要求真实状态码）。</p>
 */
public class ReportUploadException extends RuntimeException {

    private final int status;
    private final String code;

    public ReportUploadException(int status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public static ReportUploadException badRequest(String code, String message) {
        return new ReportUploadException(400, code, message);
    }

    public static ReportUploadException notFound(String code, String message) {
        return new ReportUploadException(404, code, message);
    }

    public static ReportUploadException conflict(String code, String message) {
        return new ReportUploadException(409, code, message);
    }

    public static ReportUploadException unavailable(String code, String message) {
        return new ReportUploadException(503, code, message);
    }
}