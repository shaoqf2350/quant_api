package com.quantpf.research.chain;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.quantpf.domain.entity.*;
import com.quantpf.domain.enums.CardStatus;
import com.quantpf.domain.enums.HandoffStatus;
import com.quantpf.domain.enums.NotifyBizType;
import com.quantpf.domain.event.FactRevisedEvent;
import com.quantpf.domain.persistence.mapper.*;
import com.quantpf.research.json.ResearchJson;
import com.quantpf.research.notify.ResearchNotifyService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.*;

/** 失效传播写机器状态，不以备注代替阻断；保留旧内容、版本、回执与审核记录。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InvalidationPropagationService {
    private final ResearchClaimMapper claimMapper;
    private final ResearchThesisMapper thesisMapper;
    private final ResearchPredictionMapper predictionMapper;
    private final ResearchCardMapper cardMapper;
    private final CandidateHandoffMapper handoffMapper;
    private final ResearchNotifyService notifyService;

    /** 与事实状态变更同事务传播；传播失败必须回滚事实变更，不能静默丢失阻断。 */
    @Transactional(rollbackFor = Exception.class)
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT, fallbackExecution = true)
    public void onFactRevised(FactRevisedEvent event) {
        if (event == null || event.getClaimId() == null) return;
        ResearchClaim claim = claimMapper.selectById(event.getClaimId());
        if (claim == null) return;
        String reason = "事实 " + event.getClaimCode() + " 待复核：" + event.getReason();
        if (claim.getThesisId() != null) invalidateThesis(claim.getThesisId(), reason);
        // 无 thesis 也可能直接被卡引用，必须覆盖该路径。JSON 引用在 Java 精确解析，不能 LIKE 误匹配。
        List<ResearchCard> cards = cardMapper.selectList(new LambdaQueryWrapper<ResearchCard>()
            .isNotNull(ResearchCard::getFactRefs));
        if (cards != null) for (ResearchCard card : cards) {
            if (ResearchJson.readLongList(card.getFactRefs()).contains(claim.getPkId())) invalidateCard(card, reason);
        }
    }

    @Transactional(rollbackFor = Exception.class)
    public void invalidateCounter(ResearchCounterEvidence counter, String reason) {
        if (counter.getThesisId() != null) invalidateThesis(counter.getThesisId(), reason);
        if (counter.getClaimId() != null) {
            ResearchClaim claim = claimMapper.selectById(counter.getClaimId());
            if (claim != null && claim.getThesisId() != null) invalidateThesis(claim.getThesisId(), reason);
        }
        if (counter.getCardId() != null) {
            ResearchCard card = cardMapper.selectById(counter.getCardId());
            if (card != null) invalidateCard(card, reason);
        }
    }

    public void invalidateThesis(Long thesisId, String reason) {
        // 条件更新不复活终态；预测没有生命周期状态列，因此由解释状态阻断其使用。
        thesisMapper.update(null, new LambdaUpdateWrapper<ResearchThesis>()
            .eq(ResearchThesis::getPkId, thesisId).in(ResearchThesis::getStatus, "DRAFT", "ACTIVE")
            .set(ResearchThesis::getStatus, "NEEDS_RECALCULATION"));
        List<ResearchPrediction> predictions = predictionMapper.selectList(new LambdaQueryWrapper<ResearchPrediction>()
            .eq(ResearchPrediction::getThesisId, thesisId));
        if (predictions != null) for (ResearchPrediction prediction : predictions) {
            // 不改写概率域语义/历史验证统计，只补留痕；解释 NEEDS_RECALCULATION 才是机器失效依据。
            predictionMapper.update(null, new LambdaUpdateWrapper<ResearchPrediction>()
                .eq(ResearchPrediction::getPkId, prediction.getPkId())
                .set(ResearchPrediction::getRemark, note(prediction.getRemark(), reason)));
        }
        List<ResearchCard> cards = cardMapper.selectList(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getThesisId, thesisId));
        if (cards != null) for (ResearchCard card : cards) invalidateCard(card, reason);
    }

    private void invalidateCard(ResearchCard card, String reason) {
        CardStatus status;
        try { status = CardStatus.valueOf(card.getResearchStatus()); }
        catch (RuntimeException invalid) { throw new IllegalStateException("研究卡状态未知，失效传播不能跳过：" + card.getPkId(), invalid); }
        if (status.canTransitionTo(CardStatus.INVALIDATED)) {
            cardMapper.update(null, new LambdaUpdateWrapper<ResearchCard>()
                .eq(ResearchCard::getPkId, card.getPkId()).eq(ResearchCard::getResearchStatus, status.name())
                .eq(ResearchCard::getCardVersion, card.getCardVersion())
                .set(ResearchCard::getResearchStatus, CardStatus.INVALIDATED.name())
                .set(ResearchCard::getHandoffStatus, HandoffStatus.HANDOFF_INVALIDATED.name())
                .set(ResearchCard::getRemark, note(card.getRemark(), reason)));
        }
        List<CandidateHandoff> handoffs = handoffMapper.selectList(new LambdaQueryWrapper<CandidateHandoff>()
            .eq(CandidateHandoff::getCardId, card.getPkId()));
        if (handoffs != null) for (CandidateHandoff handoff : handoffs) {
            if (Set.of("HANDOFF_PENDING", "HANDOFF_VALIDATING", "HANDED_OFF").contains(handoff.getStatus())) {
                handoffMapper.update(null, new LambdaUpdateWrapper<CandidateHandoff>()
                    .eq(CandidateHandoff::getPkId, handoff.getPkId()).eq(CandidateHandoff::getStatus, handoff.getStatus())
                    .set(CandidateHandoff::getStatus, HandoffStatus.HANDOFF_INVALIDATED.name())
                    .set(CandidateHandoff::getRejectReason, StrUtil.maxLength("待重新研究/复核：" + reason, 480)));
                // receipt_at/event_published 不清除：历史曾交接的证据保留，不伪造撤销回执。
            }
        }
        try {
            notifyService.sendToCreator(NotifyBizType.REVIEW_PENDING, card.getPkId(), "研究卡已失效，等待重新研究",
                StrUtil.maxLength(reason, 480), "/quant/research/card?pkId=" + card.getPkId(), card.getCreateBy());
        } catch (RuntimeException notificationFailure) {
            log.warn("失效状态已落库，复核通知失败，cardId={}", card.getPkId(), notificationFailure);
        }
    }

    private String note(String old, String reason) {
        return StrUtil.maxLength("[待复核]" + reason + "；" + StrUtil.nullToEmpty(old), 480);
    }
}
