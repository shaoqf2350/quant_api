package com.quantpf.domain.enums;

/**
 * 多智能体立场（《详设_2 落地指导》§1.5-④）。
 * <p>对应数据库列 {@code quantpf_agent_debate_message.stance}。</p>
 */
public enum AgentStance implements QuantDictEnum {

    BULLISH("看多"),
    BEARISH("看空"),
    NEUTRAL("中性");

    private final String desc;

    AgentStance(String desc) {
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
        for (AgentStance item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
