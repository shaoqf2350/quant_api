package com.quantpf.domain.enums;

/**
 * 筛选结果类型（《详设_2 落地指导》§1.5-⑪）。
 * <p>对应数据库列 {@code quantpf_candidate_assessment.result_type}。</p>
 * <p>硬门禁先于评分；任一硬门禁失败即 REJECT 并登记 reason_code。</p>
 */
public enum ScreeningResultType implements QuantDictEnum {

    PASS("入选"),
    REJECT("淘汰"),
    DEFER("暂缓"),
    OPPORTUNITY_PASSED("机会已过"),
    NO_MATCH("不匹配"),
    INVALIDATED("已失效"),
    EXPIRED("已过期");

    private final String desc;

    ScreeningResultType(String desc) {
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
        for (ScreeningResultType item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
