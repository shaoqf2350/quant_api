package com.quantpf.domain.enums;

/**
 * 任务执行路由（《详设_2 落地指导》§1.4.1（详设0 §5.12.1））。
 * <p>对应数据库列 {@code quantpf_research_task.execution_route / quantpf_research_task_run.execution_route}。</p>
 * <p>审批后的直连降级必须登记 DIFY_FALLBACK_DIRECT 并独立审计。</p>
 */
public enum ExecutionRoute implements QuantDictEnum {

    DIFY_STANDARD("Dify标准链路"),
    DIFY_FALLBACK_DIRECT("审批降级直连");

    private final String desc;

    ExecutionRoute(String desc) {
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
        for (ExecutionRoute item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
