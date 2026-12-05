package com.quantpf.domain.enums;

/**
 * 候选研究阶段（《详设_2 落地指导》§1.5-⑪（详设2 §15））。
 * <p>对应数据库列 {@code quantpf_candidate_assessment.stage}。</p>
 */
public enum CandidateStage implements QuantDictEnum {

    RESEARCH_LEAD("研究线索"),
    RESEARCH_CANDIDATE("研究候选"),
    VERIFIED_RESEARCH_CANDIDATE("已核验研究候选"),
    RESEARCH_CARD_READY("研究卡就绪"),
    RESEARCH_READY("研究就绪");

    private final String desc;

    CandidateStage(String desc) {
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
        for (CandidateStage item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
