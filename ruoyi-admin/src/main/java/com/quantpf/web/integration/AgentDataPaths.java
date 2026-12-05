package com.quantpf.web.integration;

/**
 * AGENT-DATA 契约常量（详设 §5.10.0）。
 *
 * <p>BASE / schemaVersion / health 路径三处（IP 过滤器、HMAC 过滤器、控制器、错误 advice）共用，
 * 避免各写一遍字符串导致失败体形状不一致。</p>
 *
 * @author QuantPF
 */
public final class AgentDataPaths {

    /** 契约 Base，与 §5.10.0 逐字一致。 */
    public static final String BASE = "/api/quant/agent/data/v1";

    /** 所有成功/失败响应都必须带的版本号。 */
    public static final String SCHEMA_VERSION = "qpf.agent.data.v1";

    /** 健康检查（只收 GET，豁免 HMAC 但不过 IP 白名单）。 */
    public static final String HEALTH = BASE + "/health";

    /** 验签结果在 request 上的属性名，控制器读的就是这个名字。 */
    public static final String VERIFIED_ATTRIBUTE = "qpf.integration.verified";

    private AgentDataPaths() {
    }
}
