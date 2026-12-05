package com.quantpf.domain.enums;

/**
 * 筛选触发来源（《详设_2 落地指导》§1.5-⑩）。
 * <p>对应数据库列 {@code quantpf_screening_run.trigger_source}。</p>
 */
public enum ScreeningTriggerSource implements QuantDictEnum {

    SCHEDULE_WEEKLY("周频定时"),
    SCHEDULE_DAILY("日频定时"),
    MANUAL("手动触发"),
    EVENT("事件触发"),
    REVALIDATION("复核触发");

    private final String desc;

    ScreeningTriggerSource(String desc) {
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
        for (ScreeningTriggerSource item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
