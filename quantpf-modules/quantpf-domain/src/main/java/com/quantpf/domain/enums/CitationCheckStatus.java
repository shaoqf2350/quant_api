package com.quantpf.domain.enums;

/**
 * 问答引用校验状态（《详设_2 落地指导》§1.5-⑮）。
 * <p>对应数据库列 {@code quantpf_research_qa_log.citation_check_status}。</p>
 * <p>FAILED 的回答降级为「待补充」，不作为有效回答展示历史。</p>
 */
public enum CitationCheckStatus implements QuantDictEnum {

    PENDING("待校验"),
    PASSED("校验通过"),
    FAILED("校验失败");

    private final String desc;

    CitationCheckStatus(String desc) {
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
        for (CitationCheckStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
