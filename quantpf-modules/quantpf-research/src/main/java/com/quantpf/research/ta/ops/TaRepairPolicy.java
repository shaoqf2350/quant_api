package com.quantpf.research.ta.ops;

/**
 * TA-4 门禁矩阵（纯函数，无 IO）。拒绝一律在调用方零写入。
 */
public final class TaRepairPolicy {

    private TaRepairPolicy() {
    }

    /**
     * 门禁结果。
     *
     * @param allowed 是否允许
     * @param reason  拒绝原因码
     */
    public record Decision(boolean allowed, String reason) {
        public static Decision allow() {
            return new Decision(true, null);
        }

        public static Decision deny(String reason) {
            return new Decision(false, reason);
        }
    }

    /** recallback：TA 已进入终态才允许。 */
    public static Decision recallback(String taStatus) {
        if ("DONE".equals(taStatus) || "FAILED".equals(taStatus) || "TIMED_OUT".equals(taStatus)) {
            return Decision.allow();
        }
        return Decision.deny("RECALLBACK_STATUS_NOT_TERMINAL");
    }

    /** reupload：本地产物未可用才允许；已归档任务拒绝。 */
    public static Decision reupload(String artifactState, String taskStatus) {
        if ("ARCHIVED".equals(taskStatus)) {
            return Decision.deny("TASK_ARCHIVED");
        }
        if ("PENDING_UPLOAD".equals(artifactState) || "FAILED".equals(artifactState)
            || "QUARANTINED".equals(artifactState)) {
            return Decision.allow();
        }
        if (artifactState == null) {
            return Decision.deny("REUPLOAD_NO_ARTIFACT");
        }
        return Decision.deny("REUPLOAD_ARTIFACT_AVAILABLE");
    }

    /** reanalyze：TA 已出终态且任务未被归档。 */
    public static Decision reanalyze(String taStatus, String taskStatus) {
        if ("ARCHIVED".equals(taskStatus)) {
            return Decision.deny("TASK_ARCHIVED");
        }
        if (!"FAILED".equals(taStatus) && !"DONE".equals(taStatus)) {
            return Decision.deny("REANALYZE_STATUS_NOT_TERMINAL");
        }
        if (!"DISCUSSING".equals(taskStatus) && !"PENDING".equals(taskStatus) && !"FINISHED".equals(taskStatus)) {
            return Decision.deny("REANALYZE_TASK_STATE");
        }
        return Decision.allow();
    }

    /** 动作名白名单。 */
    public static boolean validAction(String action) {
        return "recallback".equals(action) || "reupload".equals(action) || "reanalyze".equals(action);
    }
}