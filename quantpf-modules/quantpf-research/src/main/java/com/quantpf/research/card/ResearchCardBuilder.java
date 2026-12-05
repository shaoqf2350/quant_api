package com.quantpf.research.card;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.CandidateAssessment;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.ResearchCard;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchThesis;
import com.quantpf.domain.entity.ScreeningRun;
import com.quantpf.domain.enums.CardStatus;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.MessageValidity;
import com.quantpf.domain.enums.OpportunityStatus;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.ResearchCardMapper;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.domain.persistence.mapper.ResearchCounterEvidenceMapper;
import com.quantpf.domain.persistence.mapper.ResearchPredictionMapper;
import com.quantpf.domain.persistence.mapper.ResearchThesisMapper;
import com.quantpf.research.json.ResearchJson;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 研究决策卡建造者（《详设_2 落地指导》§2.1.2 建造者模式 / §2.3 ResearchCardAppService，详设2 §17）。
 *
 * <p>从 CandidateAssessment(result=PASS) + 关联 thesis/prediction/claims/counterEvidences 组装
 * 版本化研究卡（card_version=1，只增不改）。<b>research_conclusion 由确定性模板拼接</b>
 * （方向+周期+机会状态+关键条件+研究分），全部取自结构化研究链数据，不采信 AI 文本作为结论数值；
 * ai_explanation_draft 保持为空，后续 AI 说明草稿必须醒目标注且只进展示层。</p>
 *
 * <p>幂等：同一 assessment 已生成过卡片时直接返回既有卡（筛选重跑/补偿场景不重复建卡）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ResearchCardBuilder {

    /** 卡片默认有效期天数（as_of_time + 7 天） */
    public static final int DEFAULT_VALID_DAYS = 7;
    /** 交接状态冗余列初始值（DDL 默认 'NONE'；权威状态在 handoff 表，不属于 HandoffStatus 六态） */
    private static final String HANDOFF_STATUS_NONE = "NONE";

    private final ResearchCardMapper cardMapper;
    private final ResearchClaimMapper claimMapper;
    private final ResearchThesisMapper thesisMapper;
    private final ResearchPredictionMapper predictionMapper;
    private final ResearchCounterEvidenceMapper counterEvidenceMapper;
    private final InstrumentMapper instrumentMapper;
    private final Snowflake snowflake;
    private final com.quantpf.research.analysis.FrozenAssetAnalysis assetAnalysis;
    private final com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper assessmentMapper;

    /**
     * 为 PASS 候选评估幂等创建 v1 研究卡（DRAFT 状态，进入人工审核流）。
     *
     * @param assessment 候选评估（result_type=PASS；其余状态调用方不得传入）
     * @param run        所属筛选运行（提供 as_of/rule_version/快照；可为 null，回落当前时间）
     * @return 已创建或既有的研究卡；数据不足以组卡（标的身份缺失等）返回 null 并 log.warn
     */
    @org.springframework.transaction.annotation.Transactional(rollbackFor = Exception.class)
    public ResearchCard createCardForAssessment(CandidateAssessment assessment, ScreeningRun run) {
        if (assessment == null || assessment.getPkId() == null || !"PASS".equals(assessment.getResultType())) {
            return null;
        }
        // 以已存在候选行为并发锚点；随机 cardCode 的唯一键不能防止同 assessment 并发生成两张卡。
        CandidateAssessment locked = assessmentMapper.selectOne(new LambdaQueryWrapper<CandidateAssessment>()
            .eq(CandidateAssessment::getPkId, assessment.getPkId()).last("FOR UPDATE"));
        if (locked == null || !"PASS".equals(locked.getResultType())) return null;
        ResearchCard exist = cardMapper.selectOne(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getAssessmentId, assessment.getPkId())
            .orderByDesc(ResearchCard::getCardVersion)
            .last("LIMIT 1"));
        if (exist != null) {
            log.info("研究卡幂等命中，跳过重复创建，assessmentId={}，cardCode={}，cardVersion={}",
                assessment.getPkId(), exist.getCardCode(), exist.getCardVersion());
            return exist;
        }
        ResearchCard card = build(locked, run);
        if (card == null) {
            return null;
        }
        // Serialize per-instrument version allocation across different assessments.
        instrumentMapper.selectOne(new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getId, card.getInstrumentRef()).last("FOR UPDATE"));
        ResearchCard previous = cardMapper.selectOne(new LambdaQueryWrapper<ResearchCard>()
            .eq(ResearchCard::getSubjectRef, card.getSubjectRef())
            .eq(ResearchCard::getResearchPeriod, card.getResearchPeriod())
            .eq(ResearchCard::getAssetType, card.getAssetType())
            .orderByDesc(ResearchCard::getCreateTime).orderByDesc(ResearchCard::getCardVersion).last("LIMIT 1"));
        if (previous != null) {
            card.setCardCode(previous.getCardCode());
            card.setCardVersion(previous.getCardVersion() + 1);
            card.setPreviousCardId(previous.getPkId());
        }
        try {
            cardMapper.insert(card);
        } catch (DuplicateKeyException e) {
            // uk_card_code_ver 兜底：并发建卡时查原卡返回（幂等）
            ResearchCard concurrent = cardMapper.selectOne(new LambdaQueryWrapper<ResearchCard>()
                .eq(ResearchCard::getAssessmentId, assessment.getPkId())
                .orderByDesc(ResearchCard::getCardVersion)
                .last("LIMIT 1"));
            if (concurrent != null) {
                log.info("研究卡幂等命中（唯一键兜底），assessmentId={}，cardCode={}",
                    assessment.getPkId(), concurrent.getCardCode());
                return concurrent;
            }
            throw e;
        }
        log.info("研究卡已创建，cardId={}，cardCode={}，assessmentId={}，opportunityStatus={}，validUntil={}",
            card.getPkId(), card.getCardCode(), assessment.getPkId(), card.getOpportunityStatus(), card.getValidUntil());
        return card;
    }

    /**
     * 组装研究卡实体（不落库）。
     *
     * @return 组装完成的卡片；标的身份不可解析（asset_type 无法推导，列 NOT NULL）时返回 null
     */
    public ResearchCard build(CandidateAssessment assessment, ScreeningRun run) {
        // 1. 研究链数据装载（按 subjectRef 确定性查询；只取结构化字段，不采信 AI 文本）
        LocalDateTime frozenAsOf = run == null ? null : run.getAsOfTime();
        if (frozenAsOf == null) { return null; }
        List<ResearchClaim> verifiedClaims = loadVerifiedClaims(assessment.getSubjectRef()).stream()
            .filter(c -> c.getAvailableAt() != null && !c.getAvailableAt().isAfter(frozenAsOf)
                && c.getCreateTime() != null && !c.getCreateTime().isAfter(frozenAsOf)).toList();
        ResearchThesis thesis = loadThesis(verifiedClaims);
        if (thesis == null || !"ACTIVE".equals(thesis.getStatus())) {
            log.warn("研究卡组卡中止：解释未审核生效或待重算，assessmentId={}", assessment.getPkId());
            return null;
        }
        verifiedClaims = verifiedClaims.stream().filter(c -> Objects.equals(c.getThesisId(), thesis.getPkId())).toList();
        List<ResearchPrediction> predictions = thesis == null ? List.of() : loadPredictions(thesis.getPkId());
        List<ResearchCounterEvidence> counters = thesis == null ? List.of() : loadCounterEvidences(thesis.getPkId());
        if (counters == null || counters.isEmpty() || counters.stream().anyMatch(c -> !"CHECKED".equals(c.getResponseStatus()))) {
            return null;
        }

        // 2. 标的身份与资产类型（asset_type NOT NULL，无法推导则如实拒绝组卡）
        InstrumentEntity instrument = assessment.getInstrumentId() == null
            ? null : instrumentMapper.selectById(assessment.getInstrumentId());
        String assetType = resolveAssetType(instrument);
        if (assetType == null) {
            log.warn("研究卡组卡中止：标的身份不可解析或品种类型越界，assessmentId={}，instrumentId={}，不伪造资产类型",
                assessment.getPkId(), assessment.getInstrumentId());
            return null;
        }

        ResearchPrediction primary = firstWithConditions(predictions);
        String direction = normalizeDirection(primary);
        String period = resolvePeriod(primary);
        LocalDateTime asOf = run != null && run.getAsOfTime() != null ? run.getAsOfTime() : LocalDateTime.now();

        // 3. 机会状态与消息有效性（确定性映射：PASS+方向明确 → 研究侧可行动；方向中性 → 仅观察）
        OpportunityStatus opportunity = "NEUTRAL".equals(direction) || direction == null
            ? OpportunityStatus.OBSERVE_ONLY : OpportunityStatus.ACTIONABLE_FOR_RESEARCH;

        ResearchCard card = new ResearchCard();
        card.setPkId(snowflake.nextId());
        card.setCardCode("RC-" + snowflake.nextId());
        card.setCardVersion(1);
        card.setPreviousCardId(null);
        card.setAssessmentId(assessment.getPkId());
        card.setResearchTaskId(thesis == null ? null : thesis.getResearchTaskId());
        card.setThesisId(thesis == null ? null : thesis.getPkId());
        card.setPredictionId(primary == null ? null : primary.getPkId());
        card.setAssetType(assetType);
        card.setSubjectRef(assessment.getSubjectRef());
        card.setInstrumentRef(assessment.getInstrumentId());
        card.setDirection(direction);
        card.setResearchPeriod(period);
        card.setResearchConclusion(buildConclusion(direction, period, opportunity, primary, assessment));
        card.setResearchStatus(CardStatus.DRAFT.name());
        card.setMessageValidity(opportunity == OpportunityStatus.ACTIONABLE_FOR_RESEARCH
            ? MessageValidity.FACT_VALID_ACTIONABLE.name() : null);
        card.setOpportunityStatus(opportunity.name());

        // 4. 引用清单（JSON，只存引用 pk，不复制内容）
        card.setFactRefs(ResearchJson.toJson(verifiedClaims.stream().map(ResearchClaim::getPkId).toList()));
        card.setCitationRefs(ResearchJson.toJson(verifiedClaims.stream()
            .map(ResearchClaim::getMaterialId).filter(Objects::nonNull).distinct().toList()));
        card.setCounterEvidenceRefs(ResearchJson.toJson(counters.stream()
            .map(ResearchCounterEvidence::getPkId).toList()));
        card.setFalsificationConditions(ResearchJson.toJson(predictions.stream()
            .map(ResearchPrediction::getInvalidatingConditions)
            .filter(StrUtil::isNotBlank).toList()));
        card.setUnknownItems(thesis == null ? null : thesis.getUnknownItems());

        // 5. 分析文本（全部来自结构化列，缺失即 null，不编造）
        card.setNewInformation(joinStatements(verifiedClaims));
        var assetResult = assetAnalysis.analyze(thesis.getResearchTaskId(), assetType, assessment.getInstrumentId());
        card.setFundamentalOrSupplyDemandAnalysis(ResearchJson.toJson(assetResult));
        card.setValuationBasisTermAnalysis(ResearchJson.toJson(assetResult.metrics()));

        // 6. 三周期条件式预期（V5 §10.3.1：若…则…；失效条件…）
        fillTermExpectations(card, predictions);

        // 7. 量价/概率引用（模块一特征 + 模块四验证域引用，不自算概率）
        card.setQuantFeatureSnapshotRef(assessment.getQuantFeatureSnapshotId());
        card.setProbabilityStatus(primary == null ? null : primary.getProbabilityStatus());
        card.setSampleResultRef(primary == null ? null : primary.getSampleResultRef());

        // 8. 时间/版本留痕
        card.setHandoffStatus(HANDOFF_STATUS_NONE);
        card.setAsOfTime(asOf);
        card.setValidUntil(asOf.plusDays(DEFAULT_VALID_DAYS));
        card.setExpiryAction("EXPIRE");
        card.setDataSnapshotId(assessment.getSnapshotId() != null && assessment.getSnapshotId() != 0L
            ? assessment.getSnapshotId()
            : (run == null ? null : run.getDataSnapshotId()));
        card.setRuleVersion(run == null ? assessment.getRuleVersion() : run.getRuleVersion());
        card.setCreateBy(assessment.getCreateBy());
        return card;
    }

    private List<ResearchClaim> loadVerifiedClaims(Long subjectRef) {
        if (subjectRef == null) {
            return List.of();
        }
        return claimMapper.selectList(new LambdaQueryWrapper<ResearchClaim>()
            .eq(ResearchClaim::getSubjectRef, subjectRef)
            .eq(ResearchClaim::getVerificationStatus, ClaimVerificationStatus.VERIFIED.name())
            .orderByDesc(ResearchClaim::getAvailableAt));
    }

    private ResearchThesis loadThesis(List<ResearchClaim> verifiedClaims) {
        for (ResearchClaim claim : verifiedClaims) {
            if (claim != null && claim.getThesisId() != null) {
                ResearchThesis thesis = thesisMapper.selectById(claim.getThesisId());
                if (thesis != null && "ACTIVE".equals(thesis.getStatus())) return thesis;
            }
        }
        return null;
    }

    private List<ResearchPrediction> loadPredictions(Long thesisId) {
        return predictionMapper.selectList(new LambdaQueryWrapper<ResearchPrediction>()
            .eq(ResearchPrediction::getThesisId, thesisId)
            .orderByAsc(ResearchPrediction::getPkId));
    }

    private List<ResearchCounterEvidence> loadCounterEvidences(Long thesisId) {
        return counterEvidenceMapper.selectList(new LambdaQueryWrapper<ResearchCounterEvidence>()
            .eq(ResearchCounterEvidence::getThesisId, thesisId)
            .orderByAsc(ResearchCounterEvidence::getPkId));
    }

    /**
     * 资产类型推导：模块一品种类型 STOCK→STOCK、FUTURE→FUTURES；无法推导返回 null（不伪造）。
     */
    private String resolveAssetType(InstrumentEntity instrument) {
        if (instrument == null || StrUtil.isBlank(instrument.getProductType())) {
            return null;
        }
        String productType = instrument.getProductType().toUpperCase();
        if ("STOCK".equals(productType)) {
            return ResearchAssetType.STOCK.name();
        }
        if ("FUTURE".equals(productType) || "FUTURES".equals(productType)) {
            return ResearchAssetType.FUTURES.name();
        }
        return null;
    }

    private ResearchPrediction firstWithConditions(List<ResearchPrediction> predictions) {
        for (ResearchPrediction prediction : predictions) {
            if (prediction != null && StrUtil.isNotBlank(prediction.getConditions())) {
                return prediction;
            }
        }
        return predictions.isEmpty() ? null : predictions.get(0);
    }

    /**
     * 方向确定性归一：BULLISH→LONG、BEARISH→SHORT；已是 LONG/SHORT/NEUTRAL 原样；未知返回 null。
     */
    private String normalizeDirection(ResearchPrediction prediction) {
        String raw = prediction == null ? null : prediction.getDirection();
        if (StrUtil.isBlank(raw)) {
            return null;
        }
        String upper = raw.toUpperCase();
        if ("BULLISH".equals(upper)) {
            return ResearchDirection.LONG.name();
        }
        if ("BEARISH".equals(upper)) {
            return ResearchDirection.SHORT.name();
        }
        if (ResearchDirection.LONG.name().equals(upper)
            || ResearchDirection.SHORT.name().equals(upper)
            || ResearchDirection.NEUTRAL.name().equals(upper)) {
            return upper;
        }
        log.warn("预测方向 {} 不在一期边界（LONG/SHORT/NEUTRAL），按未知处理，predictionId={}",
            raw, prediction.getPkId());
        return null;
    }

    /**
     * 周期确定性映射：预测周期串含 Y→LONG、含 M→MEDIUM、其余→SHORT；无预测返回 null。
     */
    private String resolvePeriod(ResearchPrediction prediction) {
        String horizon = prediction == null ? null : prediction.getForecastHorizon();
        if (StrUtil.isBlank(horizon)) {
            return null;
        }
        return com.quantpf.research.support.ResearchHorizons.period(horizon);
    }

    /**
     * 普通语言结论（第一层展示）：确定性模板拼接，数值全部来自结构化研究链，
     * 不采信 AI 文本作为结论数值（详设2 §17 铁律）。
     */
    private String buildConclusion(String direction, String period, OpportunityStatus opportunity,
                                   ResearchPrediction primary, CandidateAssessment assessment) {
        StringBuilder sb = new StringBuilder();
        sb.append("研究方向：").append(direction == null ? "未知（数据不足）" : ResearchDirection.descOf(direction)).append('；');
        sb.append("研究周期：").append(period == null ? "未知（数据不足）" : ResearchPeriod.descOf(period)).append('；');
        sb.append("机会状态：").append(OpportunityStatus.descOf(opportunity.name())).append('；');
        if (primary != null && StrUtil.isNotBlank(primary.getConditions())) {
            sb.append("关键条件：").append(StrUtil.maxLength(primary.getConditions(), 400)).append('；');
        } else {
            sb.append("关键条件：暂无条件式预测数据；");
        }
        if (assessment.getResearchScore() != null) {
            sb.append("研究分：").append(assessment.getResearchScore().toPlainString()).append("/70（模块二研究分，非总分）；");
        }
        sb.append("本结论由确定性模板生成（数据来源：结构化研究链），AI 说明仅为草稿展示，不作为结论数值。");
        return StrUtil.maxLength(sb.toString(), 1900);
    }

    /**
     * 估值/预期差 或 基差/期限结构分析文本：仅拼接预测表结构化列，缺数据即 null。
     */
    private String buildValuationAnalysis(ResearchPrediction prediction) {
        if (prediction == null) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        if (StrUtil.isNotBlank(prediction.getExpectedPath())) {
            parts.add("预期路径：" + prediction.getExpectedPath());
        }
        if (StrUtil.isNotBlank(prediction.getCostAdjustedExpectation())) {
            parts.add("扣成本期望（引用模块四验证域）：" + prediction.getCostAdjustedExpectation());
        }
        if (StrUtil.isNotBlank(prediction.getConfidenceInterval())) {
            parts.add("置信区间（引用模块四验证域）：" + prediction.getConfidenceInterval());
        }
        return parts.isEmpty() ? null : StrUtil.maxLength(String.join("；", parts), 1900);
    }

    /**
     * 已核验主张陈述拼接（新增信息，逐条引用 claim 编码可溯源）。
     */
    private String joinStatements(List<ResearchClaim> verifiedClaims) {
        if (verifiedClaims.isEmpty()) {
            return null;
        }
        List<String> parts = new ArrayList<>();
        for (ResearchClaim claim : verifiedClaims) {
            if (claim != null && StrUtil.isNotBlank(claim.getStatement())) {
                parts.add("[" + claim.getClaimCode() + "] " + claim.getStatement());
            }
        }
        return parts.isEmpty() ? null : StrUtil.maxLength(String.join("\n", parts), 1900);
    }

    /**
     * 三周期条件式预期填充：按预测周期串归入 SHORT/MEDIUM/LONG 三桶，
     * 模板「若 {conditions}，预期路径：{expectedPath}；失效条件：{invalidatingConditions}」。
     */
    private void fillTermExpectations(ResearchCard card, List<ResearchPrediction> predictions) {
        for (ResearchPrediction prediction : predictions) {
            if (prediction == null || StrUtil.isBlank(prediction.getForecastHorizon())) {
                continue;
            }
            String text = buildExpectationText(prediction);
            String period = com.quantpf.research.support.ResearchHorizons.period(prediction.getForecastHorizon());
            if ("LONG".equals(period)) {
                card.setLongTermExpectation(firstNonBlank(card.getLongTermExpectation(), text));
            } else if ("MEDIUM".equals(period)) {
                card.setMediumTermExpectation(firstNonBlank(card.getMediumTermExpectation(), text));
            } else if ("SHORT".equals(period)) {
                card.setShortTermExpectation(firstNonBlank(card.getShortTermExpectation(), text));
            }
        }
    }

    private String buildExpectationText(ResearchPrediction prediction) {
        StringBuilder sb = new StringBuilder("若 ");
        sb.append(StrUtil.maxLength(StrUtil.nullToDefault(prediction.getConditions(), "（条件缺失）"), 600));
        if (StrUtil.isNotBlank(prediction.getExpectedPath())) {
            sb.append("，预期路径：").append(StrUtil.maxLength(prediction.getExpectedPath(), 400));
        }
        if (StrUtil.isNotBlank(prediction.getInvalidatingConditions())) {
            sb.append("；失效条件：").append(StrUtil.maxLength(prediction.getInvalidatingConditions(), 400));
        }
        sb.append("。（概率仅引用模块四验证域，本卡不自算概率）");
        return StrUtil.maxLength(sb.toString(), 1900);
    }

    private String firstNonBlank(String current, String candidate) {
        return StrUtil.isNotBlank(current) ? current : candidate;
    }
}
