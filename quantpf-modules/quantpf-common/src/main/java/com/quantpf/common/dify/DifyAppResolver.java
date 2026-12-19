package com.quantpf.common.dify;

/**
 * Dify 应用解析器：按 {@code appCode} 解析出「服务地址 + 密钥 + 模式 + 超时」。
 *
 * <p>解析顺序（设计 §4.2）：</p>
 * <ol>
 *   <li>{@code quantpf_dify_app}（{@code enabled='Y'} 且 {@code app_code} 命中）；</li>
 *   <li>未命中 → {@link DifyProperties} 兜底（保持既有 yml/env 行为）；</li>
 *   <li>都未命中 → 抛 {@link DifyApiException}（{@code APP_NOT_CONFIGURED}）。</li>
 * </ol>
 *
 * @author QuantPF
 */
public interface DifyAppResolver {

    /**
     * 解析应用上下文。
     *
     * @param appCode 应用编码，如 {@code agent}
     * @return 解析结果（密钥仅驻留内存）
     */
    Resolved resolve(String appCode);

    /** 清空缓存（保存/删除/启停/手动刷新时调用）。 */
    void evictAll();

    /**
     * 解析结果。
     *
     * @param appCode  应用编码
     * @param baseUrl  服务地址（含 /v1）
     * @param apiKey   密钥明文（禁止落库/落日志）
     * @param mode     Dify mode
     * @param timeoutMs 读超时（毫秒），0 表示用默认
     * @param fromTable 是否来自配置表（false=env 兜底）
     */
    record Resolved(String appCode, String baseUrl, String apiKey, String mode, int timeoutMs, boolean fromTable) {
    }
}
