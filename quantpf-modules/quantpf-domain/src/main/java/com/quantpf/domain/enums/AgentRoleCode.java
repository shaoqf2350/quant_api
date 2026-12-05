package com.quantpf.domain.enums;

/**
 * 多智能体角色编码（《详设_2 落地指导》§1.5-④）。
 * <p>对应数据库列 {@code quantpf_agent_debate_message.role_code}。</p>
 */
public enum AgentRoleCode implements QuantDictEnum {

    FUNDAMENTAL("基本面分析师"),
    MARKET("市场分析师"),
    NEWS("新闻分析师"),
    SENTIMENT("情绪分析师"),
    BULL("多头研究员"),
    BEAR("空头研究员"),
    RISK_CONSERVATIVE("保守风险分析师"),
    RISK_NEUTRAL("中性风险分析师"),
    RISK_AGGRESSIVE("激进风险分析师"),
    RESEARCH_MANAGER("研究经理");

    private final String desc;

    AgentRoleCode(String desc) {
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
        for (AgentRoleCode item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
