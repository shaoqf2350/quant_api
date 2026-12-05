package com.quantpf.research.report;

/**
 * PS-1 幂等与版本策略（详设 §5.7 第 8 条）。
 *
 * <p>唯一键维度：{@code (ta_batch_id, tas_code, kind, artifact_version)}（{@code V1_50_0} 的
 * {@code uk_rsa_batch_tas_ver}）。同版本不同内容不覆盖、不新增行，直接 409。</p>
 */
public final class ReportVersionPolicy {

    private ReportVersionPolicy() {
    }

    /**
     * 已存在的同键产物。
     *
     * @param artifactId          artifact.pk_id
     * @param objectKey           已落库的对象键（幂等命中时原样返回）
     * @param sha256              已落库的 SHA-256
     * @param externalReportId    已落库的外部报告 ID
     * @param externalArtifactKey 已落库的外部产物键
     * @param availableAt         已落库的可用时间（幂等命中时按库值返回，避免每次上传时间都在变）
     */
    public record Existing(long artifactId, String objectKey, String sha256,
                           String externalReportId, String externalArtifactKey,
                           java.time.Instant availableAt) {
    }

    /** 判定结果。 */
    public enum Decision {
        /** 同版本同内容同外部标识：返回原 objectKey，不落盘不新增行。 */
        REUSE,
        /** 同版本但内容或外部标识不同：409 REPORT_IDENTITY_CONFLICT。 */
        CONFLICT
    }

    /**
     * 判定幂等命中后的动作。
     *
     * @param existing            库中同键行
     * @param sha256              本次上传的文件哈希
     * @param externalReportId    本次外部报告 ID
     * @param externalArtifactKey 本次外部产物键
     * @return {@link Decision}
     */
    public static Decision decide(Existing existing, String sha256, String externalReportId,
                                  String externalArtifactKey) {
        if (existing.sha256().equals(sha256)
            && existing.externalReportId().equals(externalReportId)
            && existing.externalArtifactKey().equals(externalArtifactKey)) {
            return Decision.REUSE;
        }
        return Decision.CONFLICT;
    }
}