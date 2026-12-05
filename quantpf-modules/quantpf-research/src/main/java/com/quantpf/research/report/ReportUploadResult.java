package com.quantpf.research.report;

import java.time.Instant;

/**
 * PS-1 上传结果（详设 §5.7 出参表）。
 *
 * @param objectKey  私有桶内对象键
 * @param sha256     服务端计算的 SHA-256
 * @param sizeBytes  字节数
 * @param mime       判定后的 MIME
 * @param uploadedAt 上传完成时间（UTC）
 * @param created    true=本次新建；false=幂等命中返回原对象
 */
public record ReportUploadResult(String objectKey, String sha256, long sizeBytes, String mime,
                                 Instant uploadedAt, boolean created) {
}