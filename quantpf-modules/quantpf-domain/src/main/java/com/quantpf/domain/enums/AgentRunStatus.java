package com.quantpf.domain.enums;

/**
 * 多智能体运行状态（《详设_2 落地指导》§1.5-③）。
 * <p>对应数据库列 {@code quantpf_agent_run.status}。</p>
 * <p>PARTIAL 必须列明缺失角色，不得冒充完整辩论。</p>
 */
public enum AgentRunStatus implements QuantDictEnum {

    QUEUED("排队中"),
    RUNNING("运行中"),
    PARTIAL("部分完成"),
    SUCCEEDED("成功"),
    FAILED("失败"),
    CANCELLED("已取消");

    private final String desc;

    AgentRunStatus(String desc) {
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
        for (AgentRunStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
