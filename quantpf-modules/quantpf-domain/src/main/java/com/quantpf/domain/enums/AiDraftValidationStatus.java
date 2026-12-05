package com.quantpf.domain.enums;

/**
 * AI 研究草稿校验状态（《详设_1 §10.3》/ 详设_2 §19.3 /《详设_2 落地指导》§1.4.2）。
 * <p>对应数据库列 {@code quantpf_ai_research_draft.validation_status}。
 * 六重校验链（Schema→引用→时间可见性→授权→身份→冲突）全部通过才置 READY_FOR_RESEARCH；
 * 校验失败保存原响应、不盲重试、不得升级 claim/card/brief。</p>
 */
public enum AiDraftValidationStatus implements QuantDictEnum {

    PENDING("待校验"),
    READY_FOR_RESEARCH("可进入研究"),
    SCHEMA_INVALID("Schema非法"),
    SOURCE_UNRESOLVED("来源未解析"),
    CLAIM_UNVERIFIED("断言未核验"),
    TIME_VISIBILITY_INVALID("时间可见性非法"),
    AUTHORIZATION_BLOCKED("授权受限"),
    SUBJECT_UNRESOLVED("主体未解析"),
    CONFLICTED("来源冲突"),
    REJECTED("已拒绝"),
    VERIFIED("已核验");

    private final String desc;

    AiDraftValidationStatus(String desc) {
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
        for (AiDraftValidationStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
