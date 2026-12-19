package com.quantpf.collector.model;

import java.time.LocalDateTime;

/**
 * 采集模块输出的标准化消息（阶段 2 由 CollectorSink 写入消息中心）。
 *
 * <p>不包含任何登录态 Cookie/密钥；原文正文由 sink 按既有消息中心规则存
 * {@code quantpf_research_message_detail.content}，来源与原始响应由 collector_raw 留证。</p>
 */
public record CollectorMessage(
    String externalId,
    String title,
    String summary,
    String body,
    String sourceUrl,
    LocalDateTime publishedAtUtc) {
}
