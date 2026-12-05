package com.quantpf.domain.enums;

/**
 * 概率验证状态（《详设_2 落地指导》§1.5-⑧（详设2 §12.2））。
 * <p>对应数据库列 {@code quantpf_research_prediction.probability_status}。</p>
 * <p>概率只引用模块四验证域结果；样本不足时禁止伪精确概率（V5 §3.2）。</p>
 */
public enum ProbabilityStatus implements QuantDictEnum {

    INSUFFICIENT_SAMPLE("样本不足"),
    PENDING_VALIDATION("待验证"),
    VALIDATED("已验证");

    private final String desc;

    ProbabilityStatus(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 按编码取描述，未知值返回原始编码（防止空指针）。
     */
    public static String descOf(String code) {
        if (code == null) {
            return null;
        }
        for (ProbabilityStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
