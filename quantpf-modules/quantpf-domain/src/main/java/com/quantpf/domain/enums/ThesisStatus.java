package com.quantpf.domain.enums;

/**
 * 研究解释状态（《详设_2 落地指导》§1.5-⑦（详设2 §12.1））。
 * <p>对应数据库列 {@code quantpf_research_thesis.status}。</p>
 * <p>事实修订→关联解释标记 NEEDS_RECALCULATION（失效传播，旧版本不覆盖）。</p>
 */
public enum ThesisStatus implements QuantDictEnum {

    DRAFT("草稿"),
    ACTIVE("生效"),
    NEEDS_RECALCULATION("待重算"),
    INVALIDATED("已失效"),
    EXPIRED("已过期");

    private final String desc;

    ThesisStatus(String desc) {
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
        for (ThesisStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
