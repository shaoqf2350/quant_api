package com.quantpf.domain.enums;

/**
 * 研究方向（《详设_1 §10.3》/《详设_2 落地指导》§1.5-⑧⑫⑭）。
 * <p>对应数据库列 {@code quantpf_research_event.direction}（事件方向 BULLISH/BEARISH 系）
 * 及模块二 {@code quantpf_research_prediction.direction}/{@code quantpf_research_card.direction}/
 * {@code quantpf_candidate_handoff.direction}（研究链方向 LONG/SHORT/NEUTRAL，非订单方向）。</p>
 */
public enum ResearchDirection implements QuantDictEnum {

    BULLISH("利多"),
    BEARISH("利空"),
    NEUTRAL("中性"),
    BIDIRECTIONAL("双向"),
    UNCERTAIN("不确定"),
    LONG("多头方向"),
    SHORT("空头方向");

    private final String desc;

    ResearchDirection(String desc) {
        this.desc = desc;
    }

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
        for (ResearchDirection item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}