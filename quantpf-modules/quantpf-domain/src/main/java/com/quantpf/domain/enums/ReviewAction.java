package com.quantpf.domain.enums;

/**
 * 人工审核动作（《详设_2 落地指导》§1.5-⑬（详设2 §18.2））。
 * <p>对应数据库列 {@code quantpf_research_review.review_action}。</p>
 * <p>OVERRIDE 理由+有效期必填，仅研究状态/排序/备注可覆盖，不得突破授权/质量/风控/Paper 门禁。</p>
 */
public enum ReviewAction implements QuantDictEnum {

    CONFIRM("确认"),
    REJECT("否决"),
    DEFER("暂缓"),
    REQUEST_MORE("要求补充"),
    OVERRIDE("覆盖调整"),
    EXPIRE("到期处理");

    private final String desc;

    ReviewAction(String desc) {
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
        for (ReviewAction item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
