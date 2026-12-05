package com.quantpf.domain.enums;

/**
 * 通知渠道（《详设_2 落地指导》§1.5-⑯）。
 * <p>对应数据库列 {@code quantpf_research_notify_record.channel}。</p>
 * <p>SSE 走底座 message 模块；EMAIL 依赖 mail.enabled，未启用时该渠道 SKIPPED 并留痕。</p>
 */
public enum NotifyChannel implements QuantDictEnum {

    SSE("站内实时推送"),
    EMAIL("邮件");

    private final String desc;

    NotifyChannel(String desc) {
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
        for (NotifyChannel item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
