package com.quantpf.domain.enums;

/**
 * 研究周期（《详设_2 落地指导》§1.4.1（详设2 §4.4））。
 * <p>对应数据库列 {@code quantpf_research_task.research_period}。</p>
 * <p>短期约2周、中期约3个月~1年、长期约半年~3年（V5 §10.3.1 三周期条件式预期）。</p>
 */
public enum ResearchPeriod implements QuantDictEnum {

    SHORT("短期"),
    MEDIUM("中期"),
    LONG("长期");

    private final String desc;

    ResearchPeriod(String desc) {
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
        for (ResearchPeriod item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
