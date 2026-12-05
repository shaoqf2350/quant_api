package com.quantpf.domain.enums;

/**
 * 筛选运行状态（《详设_2 落地指导》§1.5-⑩）。
 * <p>对应数据库列 {@code quantpf_screening_run.status}。</p>
 * <p>筛选运行只增不改，重跑新建 Run 不覆写历史。</p>
 */
public enum ScreeningRunStatus implements QuantDictEnum {

    RUNNING("运行中"),
    COMPLETED("已完成"),
    FAILED("失败"),
    CANCELLED("已取消");

    private final String desc;

    ScreeningRunStatus(String desc) {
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
        for (ScreeningRunStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
