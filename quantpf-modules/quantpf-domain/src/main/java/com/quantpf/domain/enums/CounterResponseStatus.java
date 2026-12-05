package com.quantpf.domain.enums;

/**
 * 反方响应状态（《详设_2 落地指导》§1.5-⑨）。
 * <p>对应数据库列 {@code quantpf_research_counter_evidence.response_status}。</p>
 */
public enum CounterResponseStatus implements QuantDictEnum {

    UNCHECKED("未核查"),
    CHECKED("已核查"),
    UNCHECKABLE("无法核查"),
    COUNTER_ESTABLISHED("反方成立");

    private final String desc;

    CounterResponseStatus(String desc) {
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
        for (CounterResponseStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
