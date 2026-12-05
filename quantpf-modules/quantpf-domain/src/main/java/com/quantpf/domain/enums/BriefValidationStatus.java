package com.quantpf.domain.enums;

/**
 * 每日速递校验状态（《详设_2 落地指导》§1.5-⑰）。
 * <p>对应数据库列 {@code quantpf_research_news_brief.validation_status}。</p>
 * <p>引用/授权/时间校验；AI 自创参考链接（非材料表原文 URL）即 FAILED，不得发布。</p>
 */
public enum BriefValidationStatus implements QuantDictEnum {

    PENDING("待校验"),
    PASSED("校验通过"),
    FAILED("校验失败");

    private final String desc;

    BriefValidationStatus(String desc) {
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
        for (BriefValidationStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
