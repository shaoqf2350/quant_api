package com.quantpf.research.data.spi;

/**
 * 缺失项（spec 第 710 行：{"dataset":…,"reason":…}）。
 *
 * @param dataset 数据集
 * @param reason  原因
 */
public record MissingItem(String dataset, String reason) {
}