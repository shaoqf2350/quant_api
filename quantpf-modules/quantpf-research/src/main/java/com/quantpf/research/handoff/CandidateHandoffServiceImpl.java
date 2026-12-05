package com.quantpf.research.handoff;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.CandidateAssessment;
import com.quantpf.domain.entity.CandidateHandoff;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.HandoffStatus;
import com.quantpf.domain.enums.OpportunityStatus;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.domain.event.ResearchCandidateReadyEvent;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.domain.persistence.mapper.CandidateHandoffMapper;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.vo.CandidateHandoffVo;
import com.quantpf.research.json.ResearchJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.exception.ServiceException;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 候选交接服务实现（《详设_2 落地指导》§2.3 CandidateHandoffService，详设2 §18.3/18.4）。
 *
 * <p>幂等交接：幂等键 {@code handoff:card:{cardId}:v{version}}，先查后插 + uk_handoff_idem
 * DuplicateKeyException 兜底返回原记录；payload 只传引用不复制内容；创建成功发布
 * ResearchCandidateReadyEvent 并回写 event_published=1。卡片过期或关联事实 INVALIDATED 时置
 * HANDOFF_INVALIDATED（QPF-RESEARCH-007），无下游副作用（不发布事件）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CandidateHandoffServiceImpl implements ICandidateHandoffService {

    /** 交接失效错误码语义（附录 B：卡片过期/事实失效） */
    private static final String ERR_HANDOFF_INVALIDATED = "QPF-RESEARCH-007";

    private final CandidateHandoffMapper handoffMapper;
    private final ResearchCardMapper cardMapper;
    private final CandidateAssessmentMapper assessmentMapper;
    private final ResearchClaimMapper claimMapper;
    private final ApplicationEventPublisher eventPublisher;
    private final Snowflake snowflake;
    private final com.quantpf.domain.persistence.mapper.ResearchThesisMapper thesisMapper;
    private final com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper counterMapper;
    private final com.quantpf.research.fact.FactMaterialAuthority materialAuthority;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public CandidateHandoff createHandoff(Long cardId, Integer cardVersion, Long candidateId, String correlationId) {
        if (cardId == null) {
            throw new ServiceException("创建交接失败：cardId 不能为空");
        }
        if (cardVersion == null || cardVersion < 1) throw new ServiceException("交接必须指定研究卡版本");
        int version = cardVersion;
        String idempotencyKey = "handoff:card:" + cardId + ":v" + version;

        // 先核对当前状态与版本，不能通过幂等命中绕过已失效基础研究。
        ResearchCard card = cardMapper.selectOne(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getPkId, cardId).last("FOR UPDATE"));
        if (card == null) throw new ServiceException("创建交接失败：研究卡不存在，cardId=" + cardId);
        if (!cardVersion.equals(card.getCardVersion())) throw new ServiceException("交接卡片版本冲突", 409);
        if (candidateId != null && !candidateId.equals(card.getAssessmentId())) throw new ServiceException("交接候选不属于该卡片");
        Long resolvedCandidateId = card.getAssessmentId();
        if (resolvedCandidateId == null) throw new ServiceException("研究卡缺少候选评估，不能伪造交接");
        String invalidateReason = resolveInvalidateReason(card);
        CandidateHandoff existing = selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            if (invalidateReason != null && java.util.Set.of("HANDOFF_PENDING", "HANDOFF_VALIDATING", "HANDED_OFF").contains(existing.getStatus())) {
                handoffMapper.update(null, new LambdaUpdateWrapper<CandidateHandoff>()
                    .eq(CandidateHandoff::getPkId, existing.getPkId()).eq(CandidateHandoff::getStatus, existing.getStatus())
                    .set(CandidateHandoff::getStatus, HandoffStatus.HANDOFF_INVALIDATED.name())
                    .set(CandidateHandoff::getRejectReason, StrUtil.maxLength(invalidateReason, 480)));
                existing.setStatus(HandoffStatus.HANDOFF_INVALIDATED.name());
                existing.setRejectReason(invalidateReason);
            }
            return existing;
        }

        CandidateHandoff handoff = buildHandoff(card, version, resolvedCandidateId, idempotencyKey, correlationId);
        if (invalidateReason != null) {
            handoff.setStatus(HandoffStatus.HANDOFF_INVALIDATED.name());
            handoff.setRejectReason(StrUtil.maxLength(invalidateReason, 480));
            handoff.setEventPublished(0);
            log.warn("交接失效（{}）：{}，cardId={}，handoffCode={}",
                ERR_HANDOFF_INVALIDATED, invalidateReason, cardId, handoff.getHandoffCode());
            return insertWithIdempotentFallback(handoff, idempotencyKey);
        }

        // 无模块三真实回执：保持待交接；事件发出不等于对方已接收。
        handoff.setStatus(HandoffStatus.HANDOFF_PENDING.name());
        handoff.setReceiptAt(null);
        handoff.setEventPublished(0);
        CandidateHandoff saved = insertWithIdempotentFallback(handoff, idempotencyKey);
        if (saved != handoff) {
            // 并发下唯一键兜底命中既有记录：不重复发布事件
            log.info("交接幂等命中（唯一键兜底），跳过事件发布，idempotencyKey={}", idempotencyKey);
            return saved;
        }

        // 5. 发布 ResearchCandidateReadyEvent（AFTER_COMMIT 消费）+ 回写 event_published=1
        eventPublisher.publishEvent(new ResearchCandidateReadyEvent(
            saved.getPkId(), saved.getHandoffCode(), cardId, card.getCardCode(), resolvedCandidateId));
        handoffMapper.update(null, new LambdaUpdateWrapper<CandidateHandoff>()
            .eq(CandidateHandoff::getPkId, saved.getPkId())
            .set(CandidateHandoff::getEventPublished, 1));
        saved.setEventPublished(1);

        // 6. 冗余回写卡片交接状态（权威仍在本表）
        cardMapper.update(null, new LambdaUpdateWrapper<ResearchCard>()
            .eq(ResearchCard::getPkId, cardId)
            .set(ResearchCard::getHandoffStatus, HandoffStatus.HANDOFF_PENDING.name()));

        log.info("交接创建成功，handoffId={}，handoffCode={}，cardId={}，candidateId={}",
            saved.getPkId(), saved.getHandoffCode(), cardId, resolvedCandidateId);
        // 模块三回执接入后才能推进 HANDED_OFF / receipt_at，当前只表示待交接。
        return saved;
    }

    /**
     * 失效原因判定：卡片过期（valid_until &lt; now）或关联事实（fact_refs 指向的 claim）INVALIDATED。
     *
     * @return 失效原因文本；未失效返回 null
     */
    @Override
    public void assertReviewable(ResearchCard card) {
        String reason = resolveInvalidateReason(card, false);
        if (reason != null) throw new ServiceException("研究基础未通过：" + reason);
    }

    private String resolveInvalidateReason(ResearchCard card) {
        return resolveInvalidateReason(card, true);
    }

    private String resolveInvalidateReason(ResearchCard card, boolean requireApproved) {
        if (requireApproved && !"APPROVED".equals(card.getResearchStatus())) return "研究卡未批准或已失效";
        ResearchCard latest = cardMapper.selectOne(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getCardCode, card.getCardCode()).orderByDesc(ResearchCard::getCardVersion).last("LIMIT 1"));
        if (latest == null || !java.util.Objects.equals(latest.getPkId(), card.getPkId())) return "不是研究卡最新版本";
        LocalDateTime validUntil = card.getValidUntil();
        if (validUntil == null || !validUntil.isAfter(LocalDateTime.now())) return "研究卡有效期未知或已过期";
        var thesis = card.getThesisId() == null ? null : thesisMapper.selectById(card.getThesisId());
        if (thesis == null || !"ACTIVE".equals(thesis.getStatus())) return "研究解释未生效或待重算";
        List<Long> claimIds = ResearchJson.readLongList(card.getFactRefs());
        if (claimIds.isEmpty()) return "研究卡缺少已核验事实引用";
        List<ResearchClaim> claims = new java.util.ArrayList<>();
        for (List<Long> batch : CollUtil.split(claimIds, 600)) claims.addAll(claimMapper.selectBatchIds(batch));
        if (claims.size() != new java.util.HashSet<>(claimIds).size()) return "关联事实缺失";
        for (ResearchClaim claim : claims) {
            if (!ClaimVerificationStatus.VERIFIED.name().equals(claim.getVerificationStatus())) return "关联事实未核验、冲突、修订或失效";
            if (!java.util.Objects.equals(claim.getThesisId(), thesis.getPkId())) return "事实不属于卡片解释版本";
            try { materialAuthority.assertVerifiedMetadata(claim, thesis.getAsOfTime()); }
            catch (ServiceException invalid) { return invalid.getMessage(); }
        }
        List<com.quantpf.domain.entity.ResearchCounterEvidence> counters = counterMapper.selectList(
            new LambdaQueryWrapper<com.quantpf.domain.entity.ResearchCounterEvidence>()
                .eq(com.quantpf.domain.entity.ResearchCounterEvidence::getThesisId, thesis.getPkId()));
        if (counters == null || counters.isEmpty() || counters.stream().anyMatch(c -> !"CHECKED".equals(c.getResponseStatus()))) {
            return "反方研究缺失或未通过核查";
        }
        return null;
    }

    /**
     * 组装交接记录（payload 只传引用，不复制内容）。
     */
    private CandidateHandoff buildHandoff(ResearchCard card, int version, Long candidateId,
                                          String idempotencyKey, String correlationId) {
        CandidateAssessment assessment = candidateId == null ? null : assessmentMapper.selectById(candidateId);
        CandidateHandoff handoff = new CandidateHandoff();
        handoff.setPkId(snowflake.nextId());
        handoff.setHandoffCode("HO-" + snowflake.nextId());
        handoff.setCardId(card.getPkId());
        handoff.setCardVersion(version);
        handoff.setCandidateId(candidateId);
        handoff.setDirection(card.getDirection());
        handoff.setResearchPeriod(card.getResearchPeriod());
        handoff.setOpportunityStatus(card.getOpportunityStatus());
        handoff.setResearchScore(assessment == null ? null : assessment.getResearchScore());
        handoff.setPayloadRefs(buildPayloadRefs(card, assessment));
        handoff.setIdempotencyKey(idempotencyKey);
        handoff.setCorrelationId(correlationId);
        handoff.setCausationId(card.getCardCode());
        handoff.setValidUntil(card.getValidUntil());
        handoff.setCreateBy(card.getCreateBy());
        return handoff;
    }

    /**
     * payload 引用清单（JSON）：事实/反方/条件/快照引用，只传引用不复制内容（详设2 §18.3）。
     */
    private String buildPayloadRefs(ResearchCard card, CandidateAssessment assessment) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cardId", card.getPkId());
        payload.put("cardCode", card.getCardCode());
        payload.put("cardVersion", card.getCardVersion());
        payload.put("assessmentId", card.getAssessmentId());
        payload.put("thesisId", card.getThesisId());
        payload.put("predictionId", card.getPredictionId());
        payload.put("factRefs", ResearchJson.readLongList(card.getFactRefs()));
        payload.put("counterEvidenceRefs", ResearchJson.readLongList(card.getCounterEvidenceRefs()));
        payload.put("citationRefs", ResearchJson.readLongList(card.getCitationRefs()));
        payload.put("quantFeatureSnapshotRef", card.getQuantFeatureSnapshotRef());
        payload.put("dataSnapshotId", card.getDataSnapshotId());
        if (assessment != null) {
            payload.put("researchScore", assessment.getResearchScore());
            payload.put("screeningRunId", assessment.getScreeningRunId());
        }
        return ResearchJson.toJson(payload);
    }

    /**
     * 先查后插的并发兜底：唯一键（uk_handoff_idem）冲突时查原记录返回（幂等）。
     *
     * @return 实际落库/既有的记录；入参 handoff 表示本次新插入成功
     */
    private CandidateHandoff insertWithIdempotentFallback(CandidateHandoff handoff, String idempotencyKey) {
        try {
            handoffMapper.insert(handoff);
            return handoff;
        } catch (DuplicateKeyException e) {
            CandidateHandoff concurrent = selectByIdempotencyKey(idempotencyKey);
            if (concurrent != null) {
                return concurrent;
            }
            throw new ServiceException("交接创建冲突：幂等键已被占用（" + idempotencyKey + "）");
        }
    }

    private CandidateHandoff selectByIdempotencyKey(String idempotencyKey) {
        if (StrUtil.isBlank(idempotencyKey)) {
            return null;
        }
        return handoffMapper.selectOne(new LambdaQueryWrapper<CandidateHandoff>()
            .eq(CandidateHandoff::getIdempotencyKey, idempotencyKey)
            .orderByDesc(CandidateHandoff::getPkId)
            .last("LIMIT 1"));
    }

    @Override
    public PageResult<CandidateHandoffVo> queryPage(String status, Long cardId, PageQuery pageQuery) {
        LambdaQueryWrapper<CandidateHandoff> wrapper = new LambdaQueryWrapper<CandidateHandoff>()
            .eq(StrUtil.isNotBlank(status), CandidateHandoff::getStatus, status)
            .eq(cardId != null, CandidateHandoff::getCardId, cardId)
            .orderByDesc(CandidateHandoff::getCreateTime);
        Page<CandidateHandoff> page = handoffMapper.selectPage(pageQuery.build(), wrapper);
        List<CandidateHandoffVo> rows = page.getRecords().stream().map(this::toVo).collect(Collectors.toList());
        return PageResult.build(rows, page.getTotal());
    }

    @Override
    public CandidateHandoffVo queryById(Long pkId) {
        CandidateHandoff entity = pkId == null ? null : handoffMapper.selectById(pkId);
        return entity == null ? null : toVo(entity);
    }

    private CandidateHandoffVo toVo(CandidateHandoff source) {
        CandidateHandoffVo vo = new CandidateHandoffVo();
        BeanUtils.copyProperties(source, vo);
        vo.setDirectionText(ResearchDirection.descOf(source.getDirection()));
        vo.setResearchPeriodText(ResearchPeriod.descOf(source.getResearchPeriod()));
        vo.setOpportunityStatusText(OpportunityStatus.descOf(source.getOpportunityStatus()));
        vo.setStatusText(HandoffStatus.descOf(source.getStatus()));
        return vo;
    }
}
