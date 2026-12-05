package com.quantpf.domain.enums;

/**
 * Dify 调用状态（《详设_2 落地指导》§1.5-②）。
 * <p>对应数据库列 {@code quantpf_dify_invocation.status}。</p>
 * <p>调用时序铁律：先落库 invocation(INITIATED) 再调用 Dify；顺序颠倒视为缺陷。</p>
 */
public enum InvocationStatus implements QuantDictEnum {

    INITIATED("已发起"),
    STREAMING("流式接收中"),
    FINISHED("已完成"),
    ERROR("错误"),
    TIMEOUT("超时");

    private final String desc;

    InvocationStatus(String desc) {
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
        for (InvocationStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
