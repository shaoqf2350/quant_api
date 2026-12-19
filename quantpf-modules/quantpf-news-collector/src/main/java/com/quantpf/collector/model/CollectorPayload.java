package com.quantpf.collector.model;

import java.util.List;

/**
 * 一次适配器抓取的结果（原始响应 + 归一化后的条目）。
 * httpStatus 为 0 表示传输异常；429/5xx 会被引擎按可重试处理。
 */
public record CollectorPayload(
    int httpStatus,
    String contentType,
    String rawBody,
    List<CollectorMessage> messages) {

    public CollectorPayload {
        messages = messages == null ? List.of() : List.copyOf(messages);
    }
}
