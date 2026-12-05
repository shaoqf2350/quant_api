package com.quantpf.domain.enums;

/**
 * 多智能体研究模式（《详设_2 落地指导》§1.5-③）。
 * <p>对应数据库列 {@code quantpf_agent_run.research_mode}。</p>
 * <p>一期辩论轮次上限=2（详设0 §5.10.3）。</p>
 */
public enum AgentResearchMode implements QuantDictEnum {

    DEBATE("多智能体辩论"),
    RISK_DEBATE("风险辩论"),
    DEEP_RESEARCH("深度研究"),
    EXPLAIN("解释说明");

    private final String desc;

    AgentResearchMode(String desc) {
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
        for (AgentResearchMode item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
