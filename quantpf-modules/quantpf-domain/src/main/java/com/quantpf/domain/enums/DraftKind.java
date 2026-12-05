package com.quantpf.domain.enums;

/**
 * AI 草稿种类（《详设_2 落地指导》§1.4.2）。
 * <p>对应数据库列 {@code quantpf_ai_research_draft.draft_kind}。</p>
 */
public enum DraftKind implements QuantDictEnum {

    DIFY("Dify工作流草稿"),
    TA_DEBATE("多智能体辩论草稿"),
    TA_RISK("风险辩论草稿"),
    BRIEF("每日速递草稿");

    private final String desc;

    DraftKind(String desc) {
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
        for (DraftKind item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
