package com.quantpf.domain.event;

import lombok.Getter;

import java.io.Serial;

/**
 * 每日速递发布事件（《详设_2 落地指导》§1.5-⑰ / §1.5-⑯ 通知触发）。
 * <p>速递校验通过 publish_status=PUBLISHED 后由 Spring Boot 发布，
 * 驱动 BRIEF_PUBLISHED 通知（SSE 站内，可选 EMAIL）；校验未过不得发布。</p>
 */
@Getter
public class BriefPublishedEvent extends QuantDomainEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 每日速递主键 */
    private final Long briefId;

    /** 新闻编码（19位：yyyyMMddHH+当日9位序号） */
    private final String newsCode;

    public BriefPublishedEvent(Long briefId, String newsCode) {
        super("research");
        this.briefId = briefId;
        this.newsCode = newsCode;
    }

    @Override
    public String getAggregateType() {
        return "ResearchNewsBrief";
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(briefId);
    }
}
