package com.quantpf.research.report;

import java.util.regex.Pattern;

/**
 * PS-1 上传表单纯内存校验（详设 §5.7 入参字段表）。
 *
 * <p>只做格式判断，不查库、不读文件——按 4A 执行顺序，这一步在验签之前。</p>
 *
 * @param pcode               PCode，19 位数字
 * @param tasCode             TASCode，1–24
 * @param symbol              证券代码，1–64
 * @param market              市场枚举，语义比对留给 ta_batch
 * @param externalReportId    外部报告 ID，1–128
 * @param externalArtifactKey 外部产物键，1–128
 * @param artifactVersion     产物版本，1–64
 * @param sha256              声明的文件 SHA-256，64 位小写 hex
 * @param schemaVersion       固定 {@code qpf.ta.report.v1}
 */
public record ReportForm(String pcode, String tasCode, String symbol, String market,
                         String externalReportId, String externalArtifactKey,
                         String artifactVersion, String sha256, String schemaVersion) {

    /** 唯一的报告 schema 版本。 */
    public static final String SCHEMA = "qpf.ta.report.v1";

    private static final Pattern PCODE = Pattern.compile("[0-9]{19}");
    private static final Pattern TAS_CODE = Pattern.compile("[A-Za-z0-9_-]{1,24}");
    private static final Pattern EXTERNAL_ID = Pattern.compile("[A-Za-z0-9._:-]{1,128}");
    private static final Pattern VERSION = Pattern.compile("[A-Za-z0-9._:-]{1,64}");
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{64}");

    /**
     * 纯内存格式校验；失败抛 {@code 400 INVALID_PARAM/INVALID_SCHEMA}。
     */
    public void validateFormat() {
        require(PCODE, pcode, "PCode");
        require(TAS_CODE, tasCode, "TASCode");
        requireText(symbol, 64, "symbol");
        requireText(market, 32, "market");
        require(EXTERNAL_ID, externalReportId, "externalReportId");
        require(EXTERNAL_ID, externalArtifactKey, "externalArtifactKey");
        require(VERSION, artifactVersion, "artifactVersion");
        require(SHA, sha256, "sha256");
        if (!SCHEMA.equals(schemaVersion)) {
            throw ReportUploadException.badRequest("INVALID_SCHEMA",
                "schemaVersion 必须为 " + SCHEMA);
        }
    }

    private static void require(Pattern pattern, String value, String field) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw ReportUploadException.badRequest("INVALID_PARAM", field + " 格式不合法");
        }
    }

    private static void requireText(String value, int max, String field) {
        if (value == null || value.isBlank() || value.length() > max) {
            throw ReportUploadException.badRequest("INVALID_PARAM", field + " 长度不合法");
        }
    }
}