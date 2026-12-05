package com.quantpf.domain.enums;

/**
 * 任务执行状态（《详设_2 落地指导》§1.5-①）。
 * <p>对应数据库列 {@code quantpf_research_task_run.status}。</p>
 */
public enum TaskRunStatus implements QuantDictEnum {

    QUEUED("排队中"),
    RUNNING("运行中"),
    PARTIAL("部分完成"),
    SUCCEEDED("成功"),
    FAILED("失败"),
    CANCELLED("已取消"),
    TIMEOUT("超时");

    private final String desc;

    TaskRunStatus(String desc) {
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
        for (TaskRunStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
