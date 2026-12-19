package com.quantpf.research.data.spi;

/**
 * 探测上下文（详设 §8.1.1）。
 *
 * @param dataset      数据集
 * @param market       市场
 * @param analysisDate 市场本地日
 * @param researchContext 已校验的研讨取数上下文；仅带凭证的 D0 会用到，旧调用方为 null
 */
public record ProbeContext(String dataset, String market, String analysisDate, ResearchContext researchContext) {

    /** 兼容既有调用方：不带研讨上下文。 */
    public ProbeContext(String dataset, String market, String analysisDate) {
        this(dataset, market, analysisDate, null);
    }
}