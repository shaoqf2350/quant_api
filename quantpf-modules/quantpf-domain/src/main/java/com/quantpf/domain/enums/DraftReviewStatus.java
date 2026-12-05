package com.quantpf.domain.enums;

/**
 * AI 草稿人工复核状态（《详设_2 落地指导》§1.4.2）。
 * <p>对应数据库列 {@code quantpf_ai_research_draft.review_status}。</p>
 */
public enum DraftReviewStatus implements QuantDictEnum {

    NONE("无需复核"),
    PENDING("待复核"),
    APPROVED("复核通过"),
    REJECTED("复核拒绝");

    private final String desc;

    DraftReviewStatus(String desc) {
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
        for (DraftReviewStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
