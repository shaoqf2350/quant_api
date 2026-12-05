package com.quantpf.research.report;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * PS-1 对象键形态（详设 §5.7 数据库写入字段表）。
 *
 * <p>唯一形态：{@code quant/research/{env}/seminars/{taskId}/{tasCode}/{sha256}{ext}}。</p>
 *
 * <ul>
 *   <li>{@code {env}}：取 {@code quantpf.research.seminar.ta.target.environment}，**必须小写**
 *       且与 artifact.environment 列同值（ta_batch 无环境列，不得从表取）；</li>
 *   <li>{@code {taskId}}：十进制；{@code {tasCode}}：表单原样；{@code {sha256}}：服务端计算的小写 hex；</li>
 *   <li>{@code {ext}}：{@code text/markdown→.md}、{@code text/plain→.txt}、{@code application/json→.json}。</li>
 * </ul>
 *
 * <p>幂等命中时不得重算——调用方直接用库里的原 {@code object_key}。</p>
 */
public final class ReportObjectKey {

    private static final Pattern SAFE = Pattern.compile("[A-Za-z0-9._-]+");

    private ReportObjectKey() {
    }

    /**
     * 生成对象键。
     *
     * @param environment 接收方环境（内部统一小写）
     * @param taskId      ta_batch.task_id
     * @param tasCode     TASCode
     * @param sha256      服务端计算的 SHA-256（小写 hex）
     * @param mime        已判定通过的 MIME
     * @return 对象键
     */
    public static String of(String environment, long taskId, String tasCode, String sha256, String mime) {
        String env = environment(environment);
        String code = requireSafe(tasCode, "tasCode");
        String hash = requireSafe(sha256, "sha256");
        return "quant/research/" + env + "/seminars/" + taskId + "/" + code + "/" + hash + ext(mime);
    }

    /**
     * 环境统一小写；含路径分隔符等危险字符直接拒绝。
     *
     * @param environment 配置值
     * @return 小写环境标识
     */
    public static String environment(String environment) {
        if (environment == null || environment.isBlank()) {
            throw ReportUploadException.badRequest("INVALID_PARAM",
                "未配置 quantpf.research.seminar.ta.target.environment");
        }
        return requireSafe(environment.trim().toLowerCase(Locale.ROOT), "environment");
    }

    /**
     * MIME 到扩展名，白名单之外不得进入本方法（前面已 400 MIME_NOT_ALLOWED）。
     *
     * @param mime 归一化后的 MIME
     * @return 扩展名（含点）
     */
    public static String ext(String mime) {
        return switch (mime == null ? "" : mime) {
            case "text/markdown" -> ".md";
            case "text/plain" -> ".txt";
            case "application/json" -> ".json";
            default -> throw ReportUploadException.badRequest("MIME_NOT_ALLOWED", "不支持的 MIME 类型");
        };
    }

    private static String requireSafe(String value, String field) {
        if (value == null || !SAFE.matcher(value).matches()) {
            throw ReportUploadException.badRequest("INVALID_PARAM", field + " 含非法字符");
        }
        return value;
    }
}