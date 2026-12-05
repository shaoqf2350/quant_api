package com.quantpf.domain.enums;

/**
 * 通知业务类型（《详设_2 落地指导》§1.5-⑯）。
 * <p>对应数据库列 {@code quantpf_research_notify_record.biz_type}。</p>
 */
public enum NotifyBizType implements QuantDictEnum {

    TASK_COMPLETED("任务完成"),
    REVIEW_PENDING("待人工复核"),
    HANDOFF_REJECTED("交接被拒"),
    BRIEF_PUBLISHED("速递发布"),
    FACT_REVISED("事实修订"),
    CARD_EXPIRING("研究卡临期");

    private final String desc;

    NotifyBizType(String desc) {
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
        for (NotifyBizType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
