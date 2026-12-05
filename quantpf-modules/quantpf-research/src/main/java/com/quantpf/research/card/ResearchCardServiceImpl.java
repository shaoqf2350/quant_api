package com.quantpf.research.card;

import cn.hutool.core.collection.CollUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.CandidateHandoff;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchReview;
import com.quantpf.domain.enums.CardStatus;
import com.quantpf.domain.enums.ClaimCertainty;
import com.quantpf.domain.enums.ClaimType;
import com.quantpf.domain.enums.ClaimVerificationMethod;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.CounterEvidenceType;
import com.quantpf.domain.enums.CounterResponseStatus;
import com.quantpf.domain.enums.HandoffStatus;
import com.quantpf.domain.enums.MessageValidity;
import com.quantpf.domain.enums.OpportunityStatus;
import com.quantpf.domain.enums.PriceSupportStatus;
import com.quantpf.domain.enums.ProbabilityStatus;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.domain.enums.ReviewAction;
import com.quantpf.domain.enums.ReviewTargetType;
import com.quantpf.domain.enums.SubjectType;
import com.quantpf.domain.persistence.mapper.CandidateHandoffMapper;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper;
import com.quantpf.domain.persistence.mapper.ResearchReviewMapper;
import com.quantpf.domain.vo.CandidateHandoffVo;
import com.quantpf.domain.vo.ResearchCardDetailVo;
import com.quantpf.domain.vo.ResearchCardVo;
import com.quantpf.domain.vo.ResearchClaimVo;
import com.quantpf.domain.vo.ResearchCounterEvidenceVo;
import com.quantpf.domain.vo.ResearchReviewVo;
import com.quantpf.research.json.ResearchJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 研究决策卡服务实现（《详设_2 落地指导》§2.3 ResearchCardAppService）。
 *
 * <p>最新版本分页采用两步查询内存过滤（避免复杂 SQL 子查询）：先取 (pk_id, card_code, card_version)
 * 投影按 card_code 分组取最新版本，再按最新 pk 批量取回并内存分页。聚合详情一次返回全部子对象，
 * 子对象用 IN 批量查询（超 600 分批）防 N+1。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResearchCardServiceImpl implements IResearchCardService {

    /** IN 批量查询单批上限（详设落地要求：超 600 分批） */
    private static final int IN_BATCH_SIZE = 600;

    private final ResearchCardMapper cardMapper;
    private final ResearchClaimMapper claimMapper;
    private final ResearchCounterEvidenceMapper counterEvidenceMapper;
    private final ResearchReviewMapper reviewMapper;
    private final CandidateHandoffMapper handoffMapper;

    @Override
    public PageResult<ResearchCardVo> queryPage(String researchStatus, String opportunityStatus,
                                                String assetType, PageQuery pageQuery) {
        // 步骤一：投影 (pk_id, card_code, card_version)，按 card_code 分组取最新版本 pk（内存过滤）
        LambdaQueryWrapper<ResearchCard> projection = new LambdaQueryWrapper<ResearchCard>()
            .select(ResearchCard::getPkId, ResearchCard::getCardCode, ResearchCard::getCardVersion)
            .orderByAsc(ResearchCard::getCardCode)
            .orderByDesc(ResearchCard::getCardVersion);
        List<ResearchCard> projected = cardMapper.selectList(projection);
        Map<String, Long> latestPkByCode = new LinkedHashMap<>();
        for (ResearchCard card : projected) {
            if (card != null && card.getCardCode() != null && card.getPkId() != null) {
                // 已按 card_version 倒序，首次出现即最新版本
                latestPkByCode.putIfAbsent(card.getCardCode(), card.getPkId());
            }
        }
        if (latestPkByCode.isEmpty()) {
            return PageResult.build(Collections.emptyList(), 0);
        }

        // 步骤二：按最新 pk 批量取回全字段（超 600 分批）+ 过滤 + 内存分页
        List<ResearchCard> latestCards = selectByIdsBatched(new ArrayList<>(latestPkByCode.values()));
        List<ResearchCard> filtered = latestCards.stream()
            .filter(card -> StrUtil.isBlank(researchStatus) || researchStatus.equals(card.getResearchStatus()))
            .filter(card -> StrUtil.isBlank(opportunityStatus) || opportunityStatus.equals(card.getOpportunityStatus()))
            .filter(card -> StrUtil.isBlank(assetType) || assetType.equals(card.getAssetType()))
            .sorted(Comparator.comparing(ResearchCard::getCreateTime,
                Comparator.nullsLast(Comparator.reverseOrder())))
            .toList();

        long total = filtered.size();
        int pageNum = pageQuery.getPageNum() == null || pageQuery.getPageNum() < 1 ? 1 : pageQuery.getPageNum();
        int pageSize = pageQuery.getPageSize() == null || pageQuery.getPageSize() < 1 ? 10 : pageQuery.getPageSize();
        int fromIndex = Math.min((pageNum - 1) * pageSize, filtered.size());
        int toIndex = Math.min(fromIndex + pageSize, filtered.size());
        List<ResearchCardVo> rows = filtered.subList(fromIndex, toIndex).stream()
            .map(this::toCardVo).collect(Collectors.toList());
        return PageResult.build(rows, total);
    }

    /**
     * 按 pk 批量取回（超 600 分批，防大 IN）。
     */
    private List<ResearchCard> selectByIdsBatched(List<Long> pkIds) {
        List<ResearchCard> result = new ArrayList<>();
        for (List<Long> batch : CollUtil.split(pkIds, IN_BATCH_SIZE)) {
            if (CollUtil.isNotEmpty(batch)) {
                result.addAll(cardMapper.selectBatchIds(batch));
            }
        }
        return result;
    }

    @Override
    public ResearchCardDetailVo queryDetail(Long pkId) {
        ResearchCard card = pkId == null ? null : cardMapper.selectById(pkId);
        if (card == null) {
            return null;
        }
        ResearchCardDetailVo detail = new ResearchCardDetailVo();
        detail.setCard(toCardVo(card));
        detail.setClaims(loadClaims(card.getFactRefs()));
        detail.setCounterEvidences(loadCounterEvidences(card.getCounterEvidenceRefs(), pkId));
        detail.setReviews(loadReviews(pkId));
        detail.setHandoff(loadHandoff(pkId));
        return detail;
    }

    /**
     * 关联事实主张：解析 fact_refs（claim pk 列表）批量取回并填充枚举文案（防 N+1）。
     */
    private List<ResearchClaimVo> loadClaims(String factRefs) {
        List<Long> claimIds = ResearchJson.readLongList(factRefs);
        if (CollUtil.isEmpty(claimIds)) {
            return Collections.emptyList();
        }
        List<ResearchClaimVo> result = new ArrayList<>();
        for (List<Long> batch : CollUtil.split(claimIds, IN_BATCH_SIZE)) {
            if (CollUtil.isEmpty(batch)) {
                continue;
            }
            List<ResearchClaimVo> vos = claimMapper.selectVoByIds(batch);
            if (vos != null) {
                vos.forEach(this::fillClaimText);
                result.addAll(vos);
            }
        }
        return result;
    }

    /**
     * 反方研究：优先解析 counter_evidence_refs；无引用则按 card_id 兜底查询。
     */
    private List<ResearchCounterEvidenceVo> loadCounterEvidences(String counterEvidenceRefs, Long cardId) {
        List<ResearchCounterEvidenceVo> result = new ArrayList<>();
        List<Long> counterIds = ResearchJson.readLongList(counterEvidenceRefs);
        if (CollUtil.isNotEmpty(counterIds)) {
            for (List<Long> batch : CollUtil.split(counterIds, IN_BATCH_SIZE)) {
                if (CollUtil.isEmpty(batch)) {
                    continue;
                }
                List<ResearchCounterEvidenceVo> vos = counterEvidenceMapper.selectVoByIds(batch);
                if (vos != null) {
                    vos.forEach(this::fillCounterText);
                    result.addAll(vos);
                }
            }
            return result;
        }
        // 兜底：按 card_id 直查（历史卡片 counter_evidence_refs 为空时）
        List<ResearchCounterEvidenceVo> byCard = counterEvidenceMapper.selectVoList(
            new LambdaQueryWrapper<ResearchCounterEvidence>()
                .eq(ResearchCounterEvidence::getCardId, cardId)
                .orderByAsc(ResearchCounterEvidence::getPkId));
        if (byCard != null) {
            byCard.forEach(this::fillCounterText);
            result.addAll(byCard);
        }
        return result;
    }

    /**
     * 人工审核/覆盖记录：按审核时间升序（一次取回）。
     */
    private List<ResearchReviewVo> loadReviews(Long cardId) {
        List<ResearchReviewVo> reviews = reviewMapper.selectVoList(
            new LambdaQueryWrapper<ResearchReview>()
                .eq(ResearchReview::getTargetType, ReviewTargetType.CARD.name())
                .eq(ResearchReview::getTargetId, cardId)
                .orderByAsc(ResearchReview::getReviewedAt));
        if (reviews == null) {
            return Collections.emptyList();
        }
        reviews.forEach(review -> {
            review.setTargetTypeText(ReviewTargetType.descOf(review.getTargetType()));
            review.setReviewActionText(ReviewAction.descOf(review.getReviewAction()));
        });
        return reviews;
    }

    /**
     * 候选交接：取该卡最新一条交接（权威状态在 handoff 表；未交接返回 null）。
     */
    private CandidateHandoffVo loadHandoff(Long cardId) {
        CandidateHandoff handoff = handoffMapper.selectOne(
            new LambdaQueryWrapper<CandidateHandoff>()
                .eq(CandidateHandoff::getCardId, cardId)
                .orderByDesc(CandidateHandoff::getCreateTime)
                .last("LIMIT 1"));
        if (handoff == null) {
            return null;
        }
        CandidateHandoffVo vo = new CandidateHandoffVo();
        BeanUtils.copyProperties(handoff, vo);
        vo.setDirectionText(ResearchDirection.descOf(handoff.getDirection()));
        vo.setResearchPeriodText(ResearchPeriod.descOf(handoff.getResearchPeriod()));
        vo.setOpportunityStatusText(OpportunityStatus.descOf(handoff.getOpportunityStatus()));
        vo.setStatusText(HandoffStatus.descOf(handoff.getStatus()));
        return vo;
    }

    @Override
    public List<ResearchCardVo> listVersions(Long pkId) {
        ResearchCard card = pkId == null ? null : cardMapper.selectById(pkId);
        if (card == null || StrUtil.isBlank(card.getCardCode())) {
            return Collections.emptyList();
        }
        List<ResearchCard> versions = cardMapper.selectList(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getCardCode, card.getCardCode())
            .orderByAsc(ResearchCard::getCardVersion));
        return versions.stream().map(this::toCardVo).collect(Collectors.toList());
    }

    private void fillClaimText(ResearchClaimVo vo) {
        if (vo == null) {
            return;
        }
        vo.setClaimTypeText(ClaimType.descOf(vo.getClaimType()));
        vo.setSubjectTypeText(SubjectType.descOf(vo.getSubjectType()));
        vo.setVerificationStatusText(ClaimVerificationStatus.descOf(vo.getVerificationStatus()));
        vo.setVerificationMethodText(ClaimVerificationMethod.descOf(vo.getVerificationMethod()));
        vo.setCertaintyText(ClaimCertainty.descOf(vo.getCertainty()));
    }

    private void fillCounterText(ResearchCounterEvidenceVo vo) {
        if (vo == null) {
            return;
        }
        vo.setCounterTypeText(CounterEvidenceType.descOf(vo.getCounterType()));
        vo.setResponseStatusText(CounterResponseStatus.descOf(vo.getResponseStatus()));
    }

    private ResearchCardVo toCardVo(ResearchCard source) {
        ResearchCardVo vo = new ResearchCardVo();
        BeanUtils.copyProperties(source, vo);
        vo.setAssetTypeText(ResearchAssetType.descOf(source.getAssetType()));
        vo.setDirectionText(ResearchDirection.descOf(source.getDirection()));
        vo.setResearchPeriodText(ResearchPeriod.descOf(source.getResearchPeriod()));
        vo.setResearchStatusText(CardStatus.descOf(source.getResearchStatus()));
        vo.setMessageValidityText(MessageValidity.descOf(source.getMessageValidity()));
        vo.setOpportunityStatusText(OpportunityStatus.descOf(source.getOpportunityStatus()));
        vo.setPriceSupportsThesisText(PriceSupportStatus.descOf(source.getPriceSupportsThesis()));
        vo.setProbabilityStatusText(ProbabilityStatus.descOf(source.getProbabilityStatus()));
        vo.setHandoffStatusText(HandoffStatus.descOf(source.getHandoffStatus()));
        return vo;
    }
}
