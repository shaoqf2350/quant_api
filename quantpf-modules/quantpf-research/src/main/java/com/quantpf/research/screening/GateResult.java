package com.quantpf.research.screening;

/**
 * 单项硬门禁评估结果（《详设_2 落地指导》§1.5-⑪ hard_gate_results JSON 元素，详设2 §15.3）。
 *
 * <p>逐项留痕：门禁编码 / 是否通过 / 证据引用。无法评估的门禁一律 {@code passed=false}
 * 且 {@code evidenceRef="DATA_INSUFFICIENT"}（宁严勿假，不得默认通过）。
 * 以 JSON 数组形式存入 {@code quantpf_candidate_assessment.hard_gate_results}。</p>
 *
 * @param gate        门禁编码（9 项固定枚举名，见 {@link HardGateEvaluator}）
 * @param passed      是否通过
 * @param evidenceRef 证据引用（如 "claim:123"、"instrument:456"、"DATA_INSUFFICIENT"）
 * @author QuantPF
 */
public record GateResult(String gate, boolean passed, String evidenceRef) {

    /** 无法评估时的统一证据引用标记（宁严勿假） */
    public static final String DATA_INSUFFICIENT = "DATA_INSUFFICIENT";

    /**
     * 通过的门禁结果。
     */
    public static GateResult pass(String gate, String evidenceRef) {
        return new GateResult(gate, true, evidenceRef);
    }

    /**
     * 不通过的门禁结果（有明确证据）。
     */
    public static GateResult fail(String gate, String evidenceRef) {
        return new GateResult(gate, false, evidenceRef);
    }

    /**
     * 无法评估的门禁结果（数据不足 → 一律不通过）。
     */
    public static GateResult insufficient(String gate) {
        return new GateResult(gate, false, DATA_INSUFFICIENT);
    }

    /**
     * 是否为「数据不足导致的不通过」。
     */
    public boolean isDataInsufficient() {
        return !passed && DATA_INSUFFICIENT.equals(evidenceRef);
    }
}
