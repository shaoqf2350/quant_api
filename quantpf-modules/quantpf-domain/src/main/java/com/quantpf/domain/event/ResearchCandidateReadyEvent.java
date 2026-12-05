package com.quantpf.domain.event;

import lombok.Getter;

import java.io.Serial;

/**
 * 研究候选就绪事件（《详设_2 落地指导》§2.1.2 观察者 / §2.3 CandidateHandoffService）。
 * <p>审核 CONFIRM→研究卡 APPROVED→幂等创建 handoff 后发布，供模块三（策略与交易决策）消费；
 * 重复交接/重复发布幂等，不产生下游副作用（handoff.event_published 标记兜底）。</p>
 */
@Getter
public class ResearchCandidateReadyEvent extends QuantDomainEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 候选交接主键 */
    private final Long handoffId;

    /** 候选交接业务编码 */
    private final String handoffCode;

    /** 研究卡主键 */
    private final Long cardId;

    /** 研究卡业务编码 */
    private final String cardCode;

    /** 候选评估主键 */
    private final Long candidateId;

    public ResearchCandidateReadyEvent(Long handoffId, String handoffCode, Long cardId, String cardCode, Long candidateId) {
        super("research");
        this.handoffId = handoffId;
        this.handoffCode = handoffCode;
        this.cardId = cardId;
        this.cardCode = cardCode;
        this.candidateId = candidateId;
    }

    @Override
    public String getAggregateType() {
        return "CandidateHandoff";
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(handoffId);
    }
}
