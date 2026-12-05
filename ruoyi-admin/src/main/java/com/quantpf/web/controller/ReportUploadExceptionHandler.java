package com.quantpf.web.controller;

import com.quantpf.web.integration.IntegrationErrorWriter;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;

import java.util.Map;

/**
 * PS-1 上传的容器级异常映射（详设 §5.7 第 7 条、§7.3 对照）。
 *
 * <p><b>只对本控制器生效</b>（{@code assignableTypes}），禁止做成全局 advice：
 * 全局会改掉 {@code SysOssController} 等旧上传端点的行为。</p>
 *
 * <p>按端点给码：PS-1 超限 → <b>400 {@code SIZE_EXCEEDED}</b>（本期无 413）；
 * PS-2 回调超限（2 MiB）在 4C 单独挂 <b>413 {@code PAYLOAD_TOO_LARGE}</b>。</p>
 */
@RestControllerAdvice(assignableTypes = ReportUploadController.class)
public class ReportUploadExceptionHandler {

    private final IntegrationErrorWriter errors;

    public ReportUploadExceptionHandler(IntegrationErrorWriter errors) {
        this.errors = errors;
    }

    /**
     * 容器 multipart 上限（21MB）命中：契约要求 400，不是 413。
     *
     * @param ex 容器异常
     * @return 400 SIZE_EXCEEDED
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public org.springframework.http.ResponseEntity<Map<String, Object>> tooLarge(MaxUploadSizeExceededException ex) {
        return errors.write(400, "SIZE_EXCEEDED", "单文件不得超过 20 MiB", false, null);
    }

    /**
     * 其它 multipart 解析失败：按参数错误处理。
     *
     * @param ex 容器异常
     * @return 400 INVALID_PARAM
     */
    @ExceptionHandler(MultipartException.class)
    public org.springframework.http.ResponseEntity<Map<String, Object>> malformed(MultipartException ex) {
        return errors.write(400, "INVALID_PARAM", "multipart 请求无法解析", false, null);
    }
}