package com.quantpf.domain.enums;

/**
 * 反方研究类型（《详设_2 落地指导》§1.5-⑨（详设2 §12.3））。
 * <p>对应数据库列 {@code quantpf_research_counter_evidence.counter_type}。</p>
 */
public enum CounterEvidenceType implements QuantDictEnum {

    COUNTER_EVIDENCE("反方证据"),
    UNKNOWN_ITEM("未知项"),
    ERROR_LINK("错误关联"),
    FALSIFICATION_CONDITION("证伪条件"),
    ALTERNATIVE_EXPLANATION("替代解释"),
    ALTERNATIVE_INSTRUMENT("替代标的");

    private final String desc;

    CounterEvidenceType(String desc) {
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
        for (CounterEvidenceType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
