package com.quantpf.domain.event;

import lombok.Getter;

import java.io.Serial;

/**
 * 事实修订事件（《详设_2 落地指导》§2.1.2 观察者 / §2.3 InvalidationPropagationService）。
 * <p>已核验事实被修订时由 Spring Boot 发布，驱动失效传播：关联 thesis/prediction/card 标记
 * NEEDS_RECALCULATION/REVIEW_REQUIRED，并向模块三发复核通知（FACT_REVISED），旧版本不被覆盖。</p>
 */
@Getter
public class FactRevisedEvent extends QuantDomainEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 事实主张主键 */
    private final Long claimId;

    /** 事实主张业务编码 */
    private final String claimCode;

    /** 修订原因 */
    private final String reason;

    public FactRevisedEvent(Long claimId, String claimCode, String reason) {
        super("research");
        this.claimId = claimId;
        this.claimCode = claimCode;
        this.reason = reason;
    }

    @Override
    public String getAggregateType() {
        return "ResearchClaim";
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(claimId);
    }
}
