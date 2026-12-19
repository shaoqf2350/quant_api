package com.quantpf.research.data.spi;

import java.time.Instant;

/**
 * 已校验的研讨取数上下文（设计 §4.3）。
 *
 * <p>只能由 {@code ResearchContextCredentialService} 验签产生，经 Controller 显式传入，
 * 不使用 ThreadLocal；不含用户身份，不能替代机器认证。</p>
 *
 * @param pCode        研讨批次号
 * @param grantId      外发授权号
 * @param environment  目标环境
 * @param asOf         固定取数时点（ISO-8601 UTC）
 * @param analysisDate 分析日（市场本地日）
 * @param expiresAt    凭证到期时刻
 */
public record ResearchContext(String pCode, String grantId, String environment, String asOf,
                              String analysisDate, Instant expiresAt) {

    /** 请求头名（客户端只负责原样传递，不解析）。 */
    public static final String HEADER = "X-QPF-Research-Context";

    /** 内部入参键：Controller 验签后放入 raw map，QueryService 取出构造 {@link AgentDataRequest}。 */
    public static final String RAW_KEY = "_qpfResearchContext";
}
