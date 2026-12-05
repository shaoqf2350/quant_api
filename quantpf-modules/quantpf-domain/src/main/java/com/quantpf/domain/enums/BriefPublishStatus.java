package com.quantpf.domain.enums;

/**
 * 每日速递发布状态（《详设_2 落地指导》§1.5-⑰）。
 * <p>对应数据库列 {@code quantpf_research_news_brief.publish_status}。</p>
 * <p>普通用户仅在「每日速递」页看到 PUBLISHED；社区讨论内容强制标注「观点线索（D级）」。</p>
 */
public enum BriefPublishStatus implements QuantDictEnum {

    DRAFT("草稿"),
    PUBLISHED("已发布"),
    WITHDRAWN("已撤回");

    private final String desc;

    BriefPublishStatus(String desc) {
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
        for (BriefPublishStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
