package com.quantpf.research.data.spi;

/**
 * 探测上下文（详设 §8.1.1）。
 *
 * @param dataset      数据集
 * @param market       市场
 * @param analysisDate 市场本地日
 */
public record ProbeContext(String dataset, String market, String analysisDate) {
}