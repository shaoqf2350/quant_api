package com.quantpf.research.message.cninfo;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 巨潮公告归一化条目（设计 §4.1）。所有时间均为 UTC 语义，披露日按 Asia/Shanghai 计算。
 *
 * @param externalId       来源公告 ID（稳定去重键）
 * @param symbol           6 位股票代码
 * @param orgId            来源组织 ID（用于拼详情链接）
 * @param title            纯文本标题（已去标签）
 * @param publishedAtUtc   来源声称的披露时刻（UTC）；不可靠时精度记为 DAY
 * @param disclosureDate   披露日（Asia/Shanghai）
 * @param timePrecision    MINUTE / DAY
 * @param detailUrl        官方详情页（HTTPS）
 * @param attachmentUrl    官方 PDF 绝对地址；未提供时为 null
 */
public record CninfoAnnouncement(String externalId,
                                 String symbol,
                                 String orgId,
                                 String title,
                                 Instant publishedAtUtc,
                                 LocalDate disclosureDate,
                                 String timePrecision,
                                 String detailUrl,
                                 String attachmentUrl) {
}
