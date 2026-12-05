package com.quantpf.domain.enums;

/**
 * 通知发送状态（《详设_2 落地指导》§1.5-⑯）。
 * <p>对应数据库列 {@code quantpf_research_notify_record.send_status}。</p>
 */
public enum NotifySendStatus implements QuantDictEnum {

    PENDING("待发送"),
    SENT("已发送"),
    FAILED("发送失败"),
    SKIPPED("已跳过");

    private final String desc;

    NotifySendStatus(String desc) {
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
        for (NotifySendStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
