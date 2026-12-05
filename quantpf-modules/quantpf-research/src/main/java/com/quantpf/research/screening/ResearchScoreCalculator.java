package com.quantpf.research.screening;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchThesis;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.CounterResponseStatus;
import com.quantpf.domain.enums.DataQualityStatus;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模块二研究分计算器（《详设_2 落地指导》§2.3 ResearchScoreCalculator，详设2 §16：四维合计 ≤ 70）。
 *
 * <p>四维：事件可信 15 / 传导链 20 / 质量 20 / 估值预期差 15。每维基于可查证据打分：
 * 有 VERIFIED 证据得基础分；<b>缺数据维度记入 unknownOrMissingDimensions 且该维 0 分</b>——
 * 不给中性分、不给默认满分（落地指导 §2.7-15）。不算策略/执行/风险 30 分（归模块三/四）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class ResearchScoreCalculator {

    /** 维度：事件可信（满分 15） */
    public static final String DIM_EVENT_CREDIBILITY = "EVENT_CREDIBILITY";
    /** 维度：传导链（满分 20） */
    public static final String DIM_TRANSMISSION_CHAIN = "TRANSMISSION_CHAIN";
    /** 维度：研究质量（满分 20） */
    public static final String DIM_RESEARCH_QUALITY = "RESEARCH_QUALITY";
    /** 维度：估值/预期差（满分 15） */
    public static final String DIM_VALUATION_EXPECTATION_GAP = "VALUATION_EXPECTATION_GAP";

    @org.springframework.beans.factory.annotation.Autowired
    private com.quantpf.research.analysis.FrozenAssetAnalysis assetAnalysis;

    /** 四维合计满分（DB CHECK research_score <= 70） */
    public static final BigDecimal MAX_TOTAL = new BigDecimal("70");
    /** PASS 最低总分（四维齐备且合计不低于该值才入选；宁严勿假） */
    public static final BigDecimal MIN_PASS_SCORE = new BigDecimal("40");

    /**
     * 对单个主体计算四维研究分（确定性规则，全部基于可查证据）。
     *
     * @param subject 筛选主体（研究链数据已预载）
     * @return 评分结果（总分/分项/证据引用/缺失维度/解释，永不为 null）
     */
    public ScoreResult calculate(ScreeningSubject subject) {
        ScoreResult result = new ScoreResult();
        List<DimensionScore> dimensions = result.getDimensions();
        dimensions.add(scoreEventCredibility(subject));
        dimensions.add(scoreTransmissionChain(subject));
        com.quantpf.research.analysis.AssetResearchResult analysis = assetAnalysis.analyze(
            subject.getThesis() == null ? null : subject.getThesis().getResearchTaskId(), subject.getAssetType(),
            subject.getInstrument() == null ? null : subject.getInstrument().getId());
        dimensions.add(assetDimension(analysis, DIM_RESEARCH_QUALITY, 20));
        dimensions.add(assetDimension(analysis, DIM_VALUATION_EXPECTATION_GAP, 15));

        BigDecimal total = BigDecimal.ZERO;
        for (DimensionScore dimension : dimensions) {
            total = total.add(dimension.getScore());
            if (dimension.isMissing()) {
                result.getUnknownOrMissingDimensions().add(dimension.getDimension());
            }
        }
        // 上限保护（各维已封顶，双保险满足 DB CHECK <= 70）
        result.setTotalScore(total.min(MAX_TOTAL));
        result.setScoreExplanation(buildExplanation(result));
        return result;
    }

    /**
     * 维度 1 事件可信（15 分）：VERIFIED 主张数量阶梯计分；无 VERIFIED 主张 → 0 分并记缺失。
     */
    private DimensionScore scoreEventCredibility(ScreeningSubject subject) {
        DimensionScore dimension = new DimensionScore(DIM_EVENT_CREDIBILITY, new BigDecimal("15"));
        List<ResearchClaim> verified = verifiedClaims(subject);
        if (verified.isEmpty()) {
            dimension.markMissing(0, "无 VERIFIED 主张，事件可信维度无法评估");
            return dimension;
        }
        int score = verified.size() >= 3 ? 15 : (verified.size() >= 2 ? 12 : 8);
        verified.forEach(c -> dimension.getEvidenceRefs().add("claim:" + c.getPkId()));
        dimension.setScore(BigDecimal.valueOf(score));
        dimension.setNote("VERIFIED 主张 " + verified.size() + " 条");
        return dimension;
    }

    /**
     * 维度 2 传导链（20 分）：thesis 传导链非空得基础 12 分；存在条件齐备预测再得 8 分；
     * 无 thesis/传导链 → 0 分并记缺失。
     */
    private DimensionScore scoreTransmissionChain(ScreeningSubject subject) {
        DimensionScore dimension = new DimensionScore(DIM_TRANSMISSION_CHAIN, new BigDecimal("20"));
        ResearchThesis thesis = subject.getThesis();
        if (thesis == null || StrUtil.isBlank(thesis.getTransmissionChain())) {
            dimension.markMissing(0, "无生效解释或传导链为空，传导链维度无法评估");
            return dimension;
        }
        int score = 12;
        dimension.getEvidenceRefs().add("thesis:" + thesis.getPkId());
        for (ResearchPrediction prediction : safe(subject.getPredictions())) {
            if (prediction != null && StrUtil.isNotBlank(prediction.getConditions())) {
                score += 8;
                dimension.getEvidenceRefs().add("prediction:" + prediction.getPkId());
                break;
            }
        }
        dimension.setScore(BigDecimal.valueOf(score));
        dimension.setNote("传导链存在" + (score >= 20 ? "，条件式预测齐备" : "，暂无条件齐备预测"));
        return dimension;
    }

    /**
     * 维度 3 研究质量（20 分）：VERIFIED 主张质量状态 AVAILABLE 得 10 分；
     * 反方问题全部处理（无 UNCHECKED）再得 10 分；质量状态数据整体缺失 → 0 分并记缺失。
     */
    private DimensionScore scoreResearchQuality(ScreeningSubject subject) {
        DimensionScore dimension = new DimensionScore(DIM_RESEARCH_QUALITY, new BigDecimal("20"));
        List<ResearchClaim> verified = verifiedClaims(subject);
        if (verified.isEmpty()) {
            dimension.markMissing(0, "无 VERIFIED 主张，质量维度无法评估");
            return dimension;
        }
        boolean qualityDataPresent = verified.stream()
            .anyMatch(c -> StrUtil.isNotBlank(c.getQualityStatus()));
        if (!qualityDataPresent) {
            dimension.markMissing(0, "VERIFIED 主张缺少质量状态数据，质量维度无法评估");
            return dimension;
        }
        int score = 0;
        long available = verified.stream()
            .filter(c -> DataQualityStatus.AVAILABLE.name().equals(c.getQualityStatus()))
            .count();
        if (available > 0) {
            score += 10;
            dimension.getEvidenceRefs().add("quality_available:" + available);
        }
        boolean hasUnchecked = safe(subject.getCounterEvidences()).stream()
            .anyMatch(c -> c != null && CounterResponseStatus.UNCHECKED.name().equals(c.getResponseStatus()));
        if (!hasUnchecked) {
            score += 10;
            dimension.getEvidenceRefs().add("counter:no_unchecked");
        }
        dimension.setScore(BigDecimal.valueOf(score));
        dimension.setNote("质量可用主张 " + available + " 条；反方未核查：" + hasUnchecked);
        return dimension;
    }

    /**
     * 维度 4 估值/预期差（15 分）：预测含预期路径或扣成本期望得基础 9 分；
     * 概率状态非样本不足（已引用模块四验证域）再得 6 分；无预测数据 → 0 分并记缺失。
     */
    private DimensionScore scoreValuationExpectationGap(ScreeningSubject subject) {
        DimensionScore dimension = new DimensionScore(DIM_VALUATION_EXPECTATION_GAP, new BigDecimal("15"));
        ResearchPrediction best = null;
        for (ResearchPrediction prediction : safe(subject.getPredictions())) {
            if (prediction != null
                && (StrUtil.isNotBlank(prediction.getExpectedPath())
                || StrUtil.isNotBlank(prediction.getCostAdjustedExpectation()))) {
                best = prediction;
                break;
            }
        }
        if (best == null) {
            dimension.markMissing(0, "无预期路径/扣成本期望数据，估值预期差维度无法评估");
            return dimension;
        }
        int score = 9;
        dimension.getEvidenceRefs().add("prediction:" + best.getPkId());
        if (StrUtil.isNotBlank(best.getProbabilityStatus())
            && !"INSUFFICIENT_SAMPLE".equals(best.getProbabilityStatus())) {
            score += 6;
            dimension.getEvidenceRefs().add("probability:" + best.getProbabilityStatus());
        }
        dimension.setScore(BigDecimal.valueOf(score));
        dimension.setNote("预期路径/扣成本期望存在；概率状态=" + best.getProbabilityStatus());
        return dimension;
    }

    private DimensionScore assetDimension(com.quantpf.research.analysis.AssetResearchResult analysis, String key, int maximum) {
        DimensionScore result = new DimensionScore(key, BigDecimal.valueOf(maximum));
        var score = analysis.scores().get(key);
        if (score == null || score.score() == null || !"COMPLETE".equals(analysis.status())) {
            result.markMissing(0, "原始结构化资产指标不足：" + analysis.missing());
        } else {
            result.setScore(score.score().min(BigDecimal.valueOf(maximum)));
            result.setNote(analysis.ruleVersion() + "；" + score.components());
            result.getEvidenceRefs().add("frozen-source:" + analysis.ruleVersion());
        }
        return result;
    }

    private List<ResearchClaim> verifiedClaims(ScreeningSubject subject) {
        return safe(subject.getClaims()).stream()
            .filter(c -> c != null && ClaimVerificationStatus.VERIFIED.name().equals(c.getVerificationStatus()))
            .toList();
    }

    private <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }

    /**
     * 确定性评分解释（普通语言，逐项列出得分与缺失原因；不采信 AI 文本）。
     */
    private String buildExplanation(ScoreResult result) {
        StringBuilder sb = new StringBuilder();
        sb.append("研究分合计 ").append(result.getTotalScore().toPlainString()).append("/70（模块二研究分，非总分）。");
        for (DimensionScore dimension : result.getDimensions()) {
            sb.append(dimension.getDimension()).append(' ')
                .append(dimension.getScore().toPlainString()).append('/').append(dimension.getMaxScore().toPlainString());
            if (dimension.isMissing()) {
                sb.append("（缺失：").append(dimension.getNote()).append('）');
            } else if (StrUtil.isNotBlank(dimension.getNote())) {
                sb.append('（').append(dimension.getNote()).append('）');
            }
            sb.append('；');
        }
        if (!result.getUnknownOrMissingDimensions().isEmpty()) {
            sb.append("缺失维度如实标记，不给默认分：").append(result.getUnknownOrMissingDimensions());
        }
        return sb.toString();
    }

    /**
     * 单维评分结果（序列化为 dimension_scores JSON 数组元素）。
     */
    @Data
    public static class DimensionScore {

        /** 维度编码 */
        private final String dimension;

        /** 维度满分 */
        private final BigDecimal maxScore;

        /** 实得分（缺失维度为 0，不给中性/默认分） */
        private BigDecimal score = BigDecimal.ZERO;

        /** 证据引用（claim/thesis/prediction pk 等） */
        private final List<String> evidenceRefs = new ArrayList<>();

        /** 是否数据缺失维度（计入 unknown_or_missing_dimensions） */
        private boolean missing;

        /** 评分说明（确定性模板文本） */
        private String note;

        public DimensionScore(String dimension, BigDecimal maxScore) {
            this.dimension = dimension;
            this.maxScore = maxScore;
        }

        /**
         * 标记为缺失维度并置 0 分（严禁默认满分/中性分）。
         */
        void markMissing(int zeroScore, String reason) {
            this.score = BigDecimal.valueOf(zeroScore);
            this.missing = true;
            this.note = reason;
        }
    }

    /**
     * 主体评分汇总结果。
     */
    @Data
    public static class ScoreResult {

        /** 四维合计（≤70） */
        private BigDecimal totalScore = BigDecimal.ZERO;

        /** 四维分项 */
        private final List<DimensionScore> dimensions = new ArrayList<>();

        /** 缺失维度编码列表（非空 → 结果只能 DEFER，不得 PASS） */
        private final List<String> unknownOrMissingDimensions = new ArrayList<>();

        /** 评分解释（普通语言） */
        private String scoreExplanation;

        /**
         * 分项证据引用汇总（dimension → evidenceRefs，序列化为 dimension_evidence_refs JSON）。
         */
        public Map<String, List<String>> evidenceRefMap() {
            Map<String, List<String>> map = new LinkedHashMap<>();
            for (DimensionScore dimension : dimensions) {
                map.put(dimension.getDimension(), dimension.getEvidenceRefs());
            }
            return map;
        }

        /**
         * PASS 判定：无缺失维度且总分达标（缺失维度 → 上层置 DEFER，宁严勿假）。
         */
        public boolean passEligible() {
            return unknownOrMissingDimensions.isEmpty() && totalScore.compareTo(MIN_PASS_SCORE) >= 0;
        }
    }
}
