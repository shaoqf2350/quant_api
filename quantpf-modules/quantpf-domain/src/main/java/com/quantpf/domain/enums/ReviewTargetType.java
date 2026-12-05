package com.quantpf.domain.enums;

/**
 * 审核对象类型（《详设_2 落地指导》§1.5-⑬）。
 * <p>对应数据库列 {@code quantpf_research_review.target_type}。</p>
 */
public enum ReviewTargetType implements QuantDictEnum {

    CARD("研究卡"),
    CLAIM("事实主张"),
    THESIS("研究解释"),
    HANDOFF("候选交接"),
    CANDIDATE("候选评估"),
    BRIEF("每日速递");

    private final String desc;

    ReviewTargetType(String desc) {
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
        for (ReviewTargetType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
