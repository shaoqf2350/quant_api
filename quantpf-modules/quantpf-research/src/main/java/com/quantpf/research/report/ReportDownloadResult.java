package com.quantpf.research.report;

/**
 * PS-1 下载（模式 A）结果（详设 §5.8）。
 *
 * @param bytes            对象字节（已校验长度与 sha256）
 * @param sha256           库内记录的 SHA-256
 * @param mime             库内 MIME（决定扩展名）
 * @param fileName         下载文件名
 * @param artifactId       artifact.pk_id（审计 aggregate_id）
 * @param artifactVersion  产物版本
 * @param humanReviewState 人工审核态（模式 A 不拦截，仅返回供日志/审计）
 * @param contentBytes     库内字节数
 */
public record ReportDownloadResult(byte[] bytes, String sha256, String mime, String fileName,
                                   long artifactId, String artifactVersion, String humanReviewState,
                                   long contentBytes) {
}