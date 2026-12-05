package com.quantpf.research.data.spi;

import java.time.Instant;
import java.util.List;

/**
 * 派发用数据切片（详设 §8.1.1）。
 *
 * @param dataStatus 数据状态
 * @param data       数据
 * @param source     来源
 * @param missing    缺失项
 * @param warnings   告警
 * @param asOf       计算时刻
 */
public record ProviderSlice(String dataStatus, Object data, SourceInfo source, List<MissingItem> missing,
                            List<String> warnings, Instant asOf) {
}