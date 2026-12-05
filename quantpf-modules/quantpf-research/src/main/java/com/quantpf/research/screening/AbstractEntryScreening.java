package com.quantpf.research.screening;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.CandidateAssessment;
import com.quantpf.domain.enums.CandidateStage;
import com.quantpf.domain.enums.RejectReasonCode;
import com.quantpf.domain.enums.ScreeningResultType;
import com.quantpf.domain.persistence.mapper.CandidateAssessmentMapper;
import com.quantpf.research.card.ResearchCardBuilder;
import com.quantpf.research.json.ResearchJson;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 四入口筛选模板方法基类（《详设_2 落地指导》§2.1.2 模板方法 / §2.3 ScreeningOrchestrator）。
 *
 * <p>骨架（四入口一致、留痕一致）：加载范围（{@link #collectSubjects}）→ 批量预载研究链（防 N+1）→
 * 逐对象 [ 硬门禁（{@link HardGateEvaluator}）→ 不通过写 REJECT+reason_code →
 * 通过则 {@link #doResearch} 钩子 → {@link ResearchScoreCalculator} 评分 → 写 CandidateAssessment ] →
 * PASS 候选生成研究卡 v1 → 回填 run 统计（{@link ScreeningRunRecorder#complete}）。</p>
 *
 * <p>铁律：硬门禁先于评分；缺失评分维度如实标记 unknown_or_missing_dimensions（DEFER，不给默认分）；
 * 无合格候选时 run 正常完成、计数为 0，严禁制造机会；单主体异常不拖垮整次运行。</p>
 *
 * @author QuantPF
 */
@Slf4j
public abstract class AbstractEntryScreening implements EntryScreeningStrategy {

    /** 单次运行主体数上限（v1 防御性限界，避免范围失控拖垮运行） */
    protected static final int MAX_SUBJECTS_PER_RUN = 5000;
    /** 评估有效期天数（与卡片默认有效期一致） */
    private static final int ASSESSMENT_VALID_DAYS = 7;

    protected final HardGateEvaluator hardGateEvaluator;
    protected final ResearchScoreCalculator scoreCalculator;
    protected final ResearchChainLoader chainLoader;
    protected final ScreeningRunRecorder runRecorder;
    protected final ResearchCardBuilder cardBuilder;
    protected final CandidateAssessmentMapper assessmentMapper;
    protected final Snowflake snowflake;

    protected AbstractEntryScreening(HardGateEvaluator hardGateEvaluator,
                                     ResearchScoreCalculator scoreCalculator,
                                     ResearchChainLoader chainLoader,
                                     ScreeningRunRecorder runRecorder,
                                     ResearchCardBuilder cardBuilder,
                                     CandidateAssessmentMapper assessmentMapper,
                                     Snowflake snowflake) {
        this.hardGateEvaluator = hardGateEvaluator;
        this.scoreCalculator = scoreCalculator;
        this.chainLoader = chainLoader;
        this.runRecorder = runRecorder;
        this.cardBuilder = cardBuilder;
        this.assessmentMapper = assessmentMapper;
        this.snowflake = snowflake;
    }

    /**
     * 模板方法：完整筛选骨架（final，子类不得改写流程，只实现钩子）。
     */
    @Override
    public final void screen(ScreeningContext ctx) {
        long startMillis = System.currentTimeMillis();
        List<ScreeningSubject> subjects = collectSubjects(ctx);
        if (subjects == null) {
            subjects = List.of();
        }
        if (subjects.size() > MAX_SUBJECTS_PER_RUN) {
            throw new org.dromara.common.core.exception.ServiceException("筛选范围超过5000个标的，请缩小范围；未静默截断");
        }
        log.info("筛选开始，runId={}，runCode={}，entryType={}，asOfTime={}，范围主体数={}",
            ctx.runId(), ctx.runCode(), entryType(), ctx.getRun().getAsOfTime(), subjects.size());

        // 批量预载研究链数据（claims/thesis/predictions/counterEvidences/marketState，防 N+1）
        chainLoader.preload(subjects, ctx.getRun().getAsOfTime());

        List<CandidateAssessment> assessments = new ArrayList<>(subjects.size());
        List<CandidateAssessment> passed = new ArrayList<>();
        int rejectCount = 0;
        int deferCount = 0;
        for (ScreeningSubject subject : subjects) {
            CandidateAssessment assessment = processSubjectSafely(ctx, subject);
            assessments.add(assessment);
            if (ScreeningResultType.PASS.name().equals(assessment.getResultType())) {
                passed.add(assessment);
            } else if (ScreeningResultType.DEFER.name().equals(assessment.getResultType())) {
                deferCount++;
            } else {
                rejectCount++;
            }
        }

        // PASS 候选按研究分降序赋 rank_within_run
        rankPassed(passed);
        if (!assessments.isEmpty()) {
            assessmentMapper.insertBatch(assessments);
        }
        // 筛选完成即为 PASS 候选生成研究卡 v1（落地指导 §2.7-16；幂等，重复运行不重复建卡）
        createCardsForPassed(passed, ctx);

        runRecorder.complete(ctx.runId(), passed.size(), rejectCount, deferCount);
        log.info("筛选结束，runId={}，runCode={}，入选={}，淘汰={}，暂缓={}，耗时={}ms",
            ctx.runId(), ctx.runCode(), passed.size(), rejectCount, deferCount,
            System.currentTimeMillis() - startMillis);
    }

    /**
     * 钩子 1：加载本入口的筛选范围（子类实现，返回已完成基础身份填充的主体列表）。
     *
     * @param ctx 筛选上下文
     * @return 主体列表（可为空列表——无合格范围时 run 正常完成，计数为 0）
     */
    protected abstract List<ScreeningSubject> collectSubjects(ScreeningContext ctx);

    /**
     * 钩子 2：单对象资产研究（子类实现差异化深研；在硬门禁通过后、评分前调用）。
     * v1 各入口以批量预载数据为准，此钩子仅做防御性归一/补充，不得伪造缺失数据。
     *
     * @param ctx     筛选上下文
     * @param subject 已通过硬门禁的主体
     */
    protected abstract void doResearch(ScreeningContext ctx, ScreeningSubject subject);

    /**
     * 单主体处理（异常隔离：单主体失败记 REJECT+DATA_INSUFFICIENT，不拖垮整次运行）。
     */
    private CandidateAssessment processSubjectSafely(ScreeningContext ctx, ScreeningSubject subject) {
        try {
            return processSubject(ctx, subject);
        } catch (Exception e) {
            log.error("单主体筛选异常，按数据不足淘汰，runId={}，subjectType={}，subjectRef={}",
                ctx.runId(), subject.getSubjectType(), subject.getSubjectRef(), e);
            CandidateAssessment assessment = baseAssessment(ctx, subject);
            assessment.setHardGateResults(ResearchJson.toJson(List.of()));
            assessment.setResultType(ScreeningResultType.REJECT.name());
            assessment.setReasonCode(RejectReasonCode.DATA_INSUFFICIENT.name());
            assessment.setStage(CandidateStage.RESEARCH_LEAD.name());
            assessment.setRemark(StrUtil.maxLength("筛选异常：" + e.getMessage(), 480));
            return assessment;
        }
    }

    /**
     * 单主体骨架：硬门禁 → doResearch → 评分 → 组装评估结果。
     */
    private CandidateAssessment processSubject(ScreeningContext ctx, ScreeningSubject subject) {
        CandidateAssessment assessment = baseAssessment(ctx, subject);

        // 1. 硬门禁先于评分（9 项逐项留痕，任一失败即 REJECT+reason_code）
        List<GateResult> gates = hardGateEvaluator.evaluate(subject, ctx);
        assessment.setHardGateResults(ResearchJson.toJson(gates));
        if (!hardGateEvaluator.allPassed(gates)) {
            String reasonCode = hardGateEvaluator.firstFailureReasonCode(gates);
            assessment.setStage(CandidateStage.RESEARCH_LEAD.name());
            assessment.setResultType(ScreeningResultType.REJECT.name());
            assessment.setReasonCode(reasonCode);
            log.info("硬门禁未通过淘汰，runId={}，subjectRef={}，reasonCode={}，门禁明细={}",
                ctx.runId(), subject.getSubjectRef(), reasonCode, assessment.getHardGateResults());
            return assessment;
        }

        // 2. 门禁通过 → 资产研究钩子 → 四维评分（缺失维度 0 分并如实标记）
        doResearch(ctx, subject);
        ResearchScoreCalculator.ScoreResult score = scoreCalculator.calculate(subject);
        assessment.setResearchScore(score.getTotalScore());
        assessment.setDimensionScores(ResearchJson.toJson(score.getDimensions()));
        assessment.setDimensionEvidenceRefs(ResearchJson.toJson(score.evidenceRefMap()));
        assessment.setScoreExplanation(score.getScoreExplanation());
        List<String> missing = score.getUnknownOrMissingDimensions();
        if (!missing.isEmpty()) {
            assessment.setUnknownOrMissingDimensions(ResearchJson.toJson(missing));
        }

        // 3. 结果判定：缺失维度 → DEFER（等待数据，不给默认分）；总分不达标 → REJECT；否则 PASS
        if (!missing.isEmpty()) {
            assessment.setStage(CandidateStage.RESEARCH_LEAD.name());
            assessment.setResultType(ScreeningResultType.DEFER.name());
            assessment.setReasonCode(RejectReasonCode.WAITING_FOR_DATA.name());
            log.info("评分维度缺失暂缓，runId={}，subjectRef={}，缺失维度={}",
                ctx.runId(), subject.getSubjectRef(), missing);
        } else if (score.getTotalScore().compareTo(ResearchScoreCalculator.MIN_PASS_SCORE) < 0) {
            assessment.setStage(CandidateStage.RESEARCH_LEAD.name());
            assessment.setResultType(ScreeningResultType.REJECT.name());
            assessment.setReasonCode(RejectReasonCode.BUSINESS_QUALITY_FAILED.name());
            log.info("研究分不达标淘汰，runId={}，subjectRef={}，score={}/70（阈值 {}）",
                ctx.runId(), subject.getSubjectRef(), score.getTotalScore(),
                ResearchScoreCalculator.MIN_PASS_SCORE);
        } else {
            assessment.setStage(CandidateStage.RESEARCH_CARD_READY.name());
            assessment.setResultType(ScreeningResultType.PASS.name());
            log.info("候选入选，runId={}，subjectRef={}，score={}/70",
                ctx.runId(), subject.getSubjectRef(), score.getTotalScore());
        }
        return assessment;
    }

    /**
     * 评估记录公共字段（pk/运行关联/主体身份/快照/版本/有效期）。
     */
    private CandidateAssessment baseAssessment(ScreeningContext ctx, ScreeningSubject subject) {
        CandidateAssessment assessment = new CandidateAssessment();
        assessment.setPkId(snowflake.nextId());
        assessment.setScreeningRunId(ctx.runId());
        assessment.setSubjectType(StrUtil.blankToDefault(subject.getSubjectType(), "INSTRUMENT"));
        assessment.setSubjectRef(subject.getSubjectRef() == null ? 0L : subject.getSubjectRef());
        assessment.setInstrumentId(subject.getInstrument() == null ? null : subject.getInstrument().getId());
        assessment.setSnapshotId(ctx.getRun().getDataSnapshotId());
        assessment.setQuantFeatureSnapshotId(subject.getFeatureSnapshot() == null
            ? null : subject.getFeatureSnapshot().getPkId());
        assessment.setRuleVersion(ctx.getRun().getRuleVersion());
        assessment.setValidUntil(ctx.getRun().getAsOfTime() == null
            ? null : ctx.getRun().getAsOfTime().plusDays(ASSESSMENT_VALID_DAYS));
        assessment.setCreateBy(ctx.getOperatorId());
        return assessment;
    }

    /**
     * PASS 候选按研究分降序赋运行内排名（分数缺失排最后；稳定排序保留收集顺序）。
     */
    private void rankPassed(List<CandidateAssessment> passed) {
        List<CandidateAssessment> sorted = new ArrayList<>(passed);
        sorted.sort(Comparator.comparing(
            (CandidateAssessment a) -> a.getResearchScore() == null ? BigDecimal.valueOf(-1) : a.getResearchScore())
            .reversed());
        for (int i = 0; i < sorted.size(); i++) {
            sorted.get(i).setRankWithinRun(i + 1);
        }
    }

    /**
     * 为 PASS 候选生成研究卡 v1（单卡失败不影响运行完成，仅告警留痕）。
     */
    private void createCardsForPassed(List<CandidateAssessment> passed, ScreeningContext ctx) {
        for (CandidateAssessment assessment : passed) {
            try {
                if (cardBuilder.createCardForAssessment(assessment, ctx.getRun()) == null) {
                    throw new IllegalStateException("研究卡生成前置条件已变化，请重新筛选");
                }
            } catch (Exception e) {
                throw new IllegalStateException("候选已保存，但研究卡生成失败，请重新筛选或联系管理员", e);
            }
        }
    }
}
