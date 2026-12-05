package com.quantpf.research.integration.security;

/**
 * 集成 HMAC 作用域（详设 §4.4）。
 *
 * <p>命名读作“A 调 B”：{@code TA_PS} 表示 TA 调 PS（TA 出站签名），
 * {@code PS_TA} 表示 PS 调 TA（我方出站签名，TA 侧验签），
 * {@code DIFY_TA} 表示 Dify 调 TA（Dify 出站签名），
 * {@code QPF_TA} 为应急直连作用域，默认关闭。</p>
 */
public enum IntegrationChannel {

    /** Dify → TA-1。 */
    DIFY_TA,
    /** TA → 我方数据面/PS-1/PS-2。 */
    TA_PS,
    /** 我方 → TA-2/TA-3/TA-4。 */
    PS_TA,
    /** 我方应急直连 TA-1，默认关闭。 */
    QPF_TA;

    /**
     * 解析作用域字面量，未登记的值一律拒绝，避免拼写差异导致越权。
     *
     * @param value 数据库中 {@code channel} 列的值
     * @return 匹配的作用域
     * @throws IllegalArgumentException 值不在白名单内
     */
    public static IntegrationChannel of(String value) {
        for (IntegrationChannel channel : values()) {
            if (channel.name().equals(value)) {
                return channel;
            }
        }
        throw new IllegalArgumentException("未登记的集成作用域");
    }
}
