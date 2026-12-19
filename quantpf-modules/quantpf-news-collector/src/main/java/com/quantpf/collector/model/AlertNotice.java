package com.quantpf.collector.model;

import java.util.Map;

/**
 * 内部告警通知（只进入 QuantPF 内部消息盒子系统消息；不含密钥/内网地址等敏感信息）。
 */
public record AlertNotice(
    String sourceCode,
    String event,
    String alertType,
    String message,
    Map<String, Object> data) {
}
