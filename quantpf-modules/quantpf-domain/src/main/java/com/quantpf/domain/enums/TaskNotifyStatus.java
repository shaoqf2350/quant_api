package com.quantpf.domain.enums;

/**
 * 任务通知状态（《详设_2 落地指导》§1.4.1）。
 * <p>对应数据库列 {@code quantpf_research_task.notify_status}。</p>
 */
public enum TaskNotifyStatus implements QuantDictEnum {

    PENDING("待发送"),
    SENT("已发送"),
    PARTIAL("部分发送"),
    SKIPPED("已跳过");

    private final String desc;

    TaskNotifyStatus(String desc) {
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
        for (TaskNotifyStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
