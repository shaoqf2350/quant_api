package com.quantpf.research.screening;

import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketState;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchThesis;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.enums.CounterEvidenceType;
import com.quantpf.domain.enums.CounterResponseStatus;
import com.quantpf.domain.enums.InstrumentStatus;
import com.quantpf.domain.enums.MarketStateCode;
import com.quantpf.domain.enums.RejectReasonCode;
import com.quantpf.domain.enums.ResearchAssetType;
import com.quantpf.domain.enums.ThesisStatus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 9 项硬门禁评估器（《详设_2 落地指导》§2.3 HardGateEvaluator，详设2 §15.3）。
 *
 * <p>逐项评估、逐项留痕（gate/passed/evidenceRef，JSON 存 hard_gate_results），不短路——
 * 一次评估输出全部 9 项结果供候选池页展开；门禁不参与加权平均，任一失败即 REJECT+reason_code。</p>
 *
 * <p>宁严勿假铁律：无法评估的门禁一律 {@code passed=false} 且 evidenceRef=DATA_INSUFFICIENT，
 * 不得默认通过、不得给中性结论。v1 可评估项全部基于模块一/研究链已有表的确定性数据。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
public class HardGateEvaluator {

    /** 门禁 1：授权状态（所用数据无未授权标记） */
    public static final String GATE_AUTHORIZATION = "AUTHORIZATION";
    /** 门禁 2：数据新鲜度（相关数据 as_of 与筛选时点差在阈值内） */
    public static final String GATE_DATA_FRESHNESS = "DATA_FRESHNESS";
    /** 门禁 3：标的身份可解析（instrument_id 非空且可查） */
    public static final String GATE_SUBJECT_RESOLVABLE = "SUBJECT_RESOLVABLE";
    /** 门禁 4：关键主张有证据（存在 VERIFIED claim） */
    public static final String GATE_CLAIM_EVIDENCED = "CLAIM_EVIDENCED";
    /** 门禁 5：研究链存在（thesis 生效） */
    public static final String GATE_THESIS_EXISTS = "THESIS_EXISTS";
    /** 门禁 6：周期/条件齐备（预测周期可解析且成立/失效条件非空） */
    public static final String GATE_PERIOD_CONDITIONS = "PERIOD_CONDITIONS";
    /** 门禁 7：反方问题已处理（无 UNCHECKED 的 FALSIFICATION_CONDITION） */
    public static final String GATE_COUNTER_QUESTIONS = "COUNTER_QUESTIONS";
    /** 门禁 8：表达合法（asset_type 在一期边界内：STOCK 仅 LONG） */
    public static final String GATE_EXPRESSION_LEGAL = "EXPRESSION_LEGAL";
    /** 门禁 9：重大风险可控（无 BLOCKED 标记：标的停牌/退市、系统性风险、反方成立） */
    public static final String GATE_RISK_CONTROLLED = "RISK_CONTROLLED";

    /** 数据新鲜度阈值（天）：主体最近数据时点与筛选时点差超过该值即过期 */
    private static final long FRESHNESS_THRESHOLD_DAYS = 7;

    /**
     * 对单个主体逐项评估 9 项硬门禁（不短路，全量留痕）。
     *
     * @param subject 筛选主体（研究链数据已预载）
     * @param ctx     筛选上下文（as_of_time 为新鲜度基准）
     * @return 9 项门禁结果（顺序固定，永不为 null/空）
     */
    public List<GateResult> evaluate(ScreeningSubject subject, ScreeningContext ctx) {
        List<GateResult> results = new ArrayList<>(9);
        LocalDateTime asOf = ctx.getRun() == null ? LocalDateTime.now() : ctx.getRun().getAsOfTime();
        if (asOf == null) {
            asOf = LocalDateTime.now();
        }
        results.add(evaluateAuthorization(subject));
        results.add(evaluateFreshness(subject, asOf));
        results.add(evaluateSubjectResolvable(subject));
        results.add(evaluateClaimEvidenced(subject));
        results.add(evaluateThesisExists(subject));
        results.add(evaluatePeriodConditions(subject));
        results.add(evaluateCounterQuestions(subject));
        results.add(evaluateExpressionLegal(subject));
        results.add(evaluateRiskControlled(subject));
        return results;
    }

    /**
     * 全部通过判定。
     */
    public boolean allPassed(List<GateResult> results) {
        if (results == null || results.isEmpty()) {
            return false;
        }
        return results.stream().allMatch(g -> g != null && g.passed());
    }

    /**
     * 首个失败门禁 → 淘汰原因码（数据不足类失败统一归 DATA_INSUFFICIENT，如实报告缺失而非误导）。
     *
     * @param results 门禁结果列表
     * @return 原因码枚举名；全部通过返回 null
     */
    public String firstFailureReasonCode(List<GateResult> results) {
        if (results == null) {
            return null;
        }
        for (GateResult result : results) {
            if (result == null || result.passed()) {
                continue;
            }
            if (result.isDataInsufficient()) {
                return RejectReasonCode.DATA_INSUFFICIENT.name();
            }
            return switch (result.gate()) {
                case GATE_AUTHORIZATION -> RejectReasonCode.AUTHORIZATION_BLOCKED.name();
                case GATE_DATA_FRESHNESS -> RejectReasonCode.DATA_STALE.name();
                case GATE_SUBJECT_RESOLVABLE -> RejectReasonCode.SUBJECT_UNRESOLVED.name();
                case GATE_CLAIM_EVIDENCED -> RejectReasonCode.FACT_UNVERIFIED.name();
                case GATE_THESIS_EXISTS -> StrUtil.startWith(result.evidenceRef(), "INVALIDATED")
                    ? RejectReasonCode.THESIS_INVALIDATED.name()
                    : RejectReasonCode.THESIS_UNSUPPORTED.name();
                case GATE_PERIOD_CONDITIONS -> RejectReasonCode.WAITING_FOR_DATA.name();
                case GATE_COUNTER_QUESTIONS -> RejectReasonCode.WAITING_FOR_REVIEW.name();
                case GATE_EXPRESSION_LEGAL -> RejectReasonCode.NO_VALID_EXPRESSION.name();
                case GATE_RISK_CONTROLLED -> StrUtil.startWith(result.evidenceRef(), "COUNTER_ESTABLISHED")
                    ? RejectReasonCode.THESIS_UNSUPPORTED.name()
                    : RejectReasonCode.LIQUIDITY_OR_CAPACITY_RISK.name();
                default -> RejectReasonCode.DATA_INSUFFICIENT.name();
            };
        }
        return null;
    }

    /**
     * 门禁 1 授权状态：所用主张数据无 UNAUTHORIZED/BLOCKED 标记。
     * 无任何主张数据 → 无法评估（DATA_INSUFFICIENT）。
     */
    private GateResult evaluateAuthorization(ScreeningSubject subject) {
        List<ResearchClaim> claims = subject.getClaims();
        if (claims == null || claims.isEmpty()) {
            return GateResult.insufficient(GATE_AUTHORIZATION);
        }
        for (ResearchClaim claim : claims) {
            String auth = claim == null ? null : claim.getAuthorizationStatus();
            if (StrUtil.isBlank(auth) || !java.util.Set.of("CONFIRMED", "PERSONAL_RESEARCH_ALLOWED")
                .contains(auth.toUpperCase(java.util.Locale.ROOT))) {
                return GateResult.fail(GATE_AUTHORIZATION, "claim:" + (claim == null ? "missing" : claim.getPkId()) + ":" + auth);
            }
        }
        return GateResult.pass(GATE_AUTHORIZATION, "claims:" + claims.size());
    }

    /**
     * 门禁 2 数据新鲜度：主体最近数据时点与筛选时点差 ≤ 阈值天数。
     */
    private GateResult evaluateFreshness(ScreeningSubject subject, LocalDateTime asOf) {
        LocalDateTime latest = subject.getLatestDataTime();
        if (latest == null) {
            return GateResult.insufficient(GATE_DATA_FRESHNESS);
        }
        if (latest.isAfter(asOf)) {
            return GateResult.fail(GATE_DATA_FRESHNESS, "future_data:" + latest);
        }
        long days = Duration.between(latest, asOf).toDays();
        if (days > FRESHNESS_THRESHOLD_DAYS) {
            return GateResult.fail(GATE_DATA_FRESHNESS, "stale:" + latest + ":" + days + "d");
        }
        return GateResult.pass(GATE_DATA_FRESHNESS, "as_of:" + latest + ":" + days + "d");
    }

    /**
     * 门禁 3 标的身份可解析：instrument_id 非空且模块一标的记录可查。
     */
    private GateResult evaluateSubjectResolvable(ScreeningSubject subject) {
        InstrumentEntity instrument = subject.getInstrument();
        if (instrument == null || instrument.getId() == null) {
            return GateResult.fail(GATE_SUBJECT_RESOLVABLE,
                "subject:" + subject.getSubjectType() + ":" + subject.getSubjectRef());
        }
        return GateResult.pass(GATE_SUBJECT_RESOLVABLE, "instrument:" + instrument.getId());
    }

    /**
     * 门禁 4 关键主张有证据：存在核验状态 VERIFIED 的主张。
     */
    private GateResult evaluateClaimEvidenced(ScreeningSubject subject) {
        List<ResearchClaim> claims = subject.getClaims();
        if (claims == null || claims.isEmpty()) {
            return GateResult.insufficient(GATE_CLAIM_EVIDENCED);
        }
        long verified = claims.stream()
            .filter(c -> c != null && ClaimVerificationStatus.VERIFIED.name().equals(c.getVerificationStatus()))
            .count();
        if (verified == 0) {
            return GateResult.fail(GATE_CLAIM_EVIDENCED, "claims:" + claims.size() + ",verified:0");
        }
        return GateResult.pass(GATE_CLAIM_EVIDENCED, "verified:" + verified);
    }

    /**
     * 门禁 5 研究链存在：thesis 存在且状态 ACTIVE（失效/过期为不通过，缺失为无法评估）。
     */
    private GateResult evaluateThesisExists(ScreeningSubject subject) {
        ResearchThesis thesis = subject.getThesis();
        if (thesis == null || thesis.getPkId() == null) {
            return GateResult.insufficient(GATE_THESIS_EXISTS);
        }
        String status = thesis.getStatus();
        if (ThesisStatus.INVALIDATED.name().equals(status) || ThesisStatus.EXPIRED.name().equals(status)) {
            return GateResult.fail(GATE_THESIS_EXISTS, "INVALIDATED:thesis:" + thesis.getPkId() + ":" + status);
        }
        if (!ThesisStatus.ACTIVE.name().equals(status)) {
            return GateResult.fail(GATE_THESIS_EXISTS, "NOT_ACTIVE:thesis:" + thesis.getPkId() + ":" + status);
        }
        return GateResult.pass(GATE_THESIS_EXISTS, "thesis:" + thesis.getPkId());
    }

    /**
     * 门禁 6 周期/条件齐备：研究周期可确定性解析，且存在成立条件与失效条件均非空的预测。
     */
    private GateResult evaluatePeriodConditions(ScreeningSubject subject) {
        List<ResearchPrediction> predictions = subject.getPredictions();
        if (predictions == null || predictions.isEmpty()) {
            return GateResult.insufficient(GATE_PERIOD_CONDITIONS);
        }
        if (StrUtil.isBlank(subject.resolvedPeriod())) {
            return GateResult.fail(GATE_PERIOD_CONDITIONS, "period:unresolved");
        }
        for (ResearchPrediction prediction : predictions) {
            if (prediction != null
                && StrUtil.isNotBlank(prediction.getConditions())
                && StrUtil.isNotBlank(prediction.getInvalidatingConditions())) {
                return GateResult.pass(GATE_PERIOD_CONDITIONS, "prediction:" + prediction.getPkId());
            }
        }
        return GateResult.fail(GATE_PERIOD_CONDITIONS, "conditions:incomplete");
    }

    /**
     * 门禁 7 反方问题已处理：不存在 UNCHECKED 状态的 FALSIFICATION_CONDITION 反方记录。
     * 无记录视为无待处理反方问题（通过并留痕计数）。
     */
    private GateResult evaluateCounterQuestions(ScreeningSubject subject) {
        List<ResearchCounterEvidence> counters = subject.getCounterEvidences();
        if (counters == null || counters.isEmpty()) {
            return GateResult.insufficient(GATE_COUNTER_QUESTIONS);
        }
        List<Long> unchecked = counters.stream()
            .filter(c -> c != null && !CounterResponseStatus.CHECKED.name().equals(c.getResponseStatus()))
            .map(ResearchCounterEvidence::getPkId)
            .toList();
        if (!unchecked.isEmpty()) {
            return GateResult.fail(GATE_COUNTER_QUESTIONS, "unchecked:" + unchecked);
        }
        return GateResult.pass(GATE_COUNTER_QUESTIONS, "counter:" + counters.size() + ",unchecked:0");
    }

    /**
     * 门禁 8 表达合法：asset_type 在一期边界（STOCK/FUTURES/SPOT）内；STOCK 仅允许 LONG；
     * 方向不可推导时无法评估。
     */
    private GateResult evaluateExpressionLegal(ScreeningSubject subject) {
        String assetType = subject.getAssetType();
        if (StrUtil.isBlank(assetType)) {
            return GateResult.insufficient(GATE_EXPRESSION_LEGAL);
        }
        boolean inBoundary = ResearchAssetType.STOCK.name().equals(assetType)
            || ResearchAssetType.FUTURES.name().equals(assetType)
            || ResearchAssetType.SPOT.name().equals(assetType);
        if (!inBoundary) {
            return GateResult.fail(GATE_EXPRESSION_LEGAL, "asset_type:" + assetType);
        }
        String direction = subject.resolvedDirection();
        if (StrUtil.isBlank(direction)) {
            return GateResult.insufficient(GATE_EXPRESSION_LEGAL);
        }
        if (ResearchAssetType.STOCK.name().equals(assetType) && !"LONG".equals(direction)) {
            // 一期边界：股票仅 LONG 表达（详设2 §15.3）
            return GateResult.fail(GATE_EXPRESSION_LEGAL, "stock:" + direction);
        }
        return GateResult.pass(GATE_EXPRESSION_LEGAL, assetType + ":" + direction);
    }

    /**
     * 门禁 9 重大风险可控：标的不处于停牌/退市、最新市场状态无系统性风险/低流动性标记、
     * 无反方成立（COUNTER_ESTABLISHED）记录。标的未解析时无法评估。
     */
    private GateResult evaluateRiskControlled(ScreeningSubject subject) {
        InstrumentEntity instrument = subject.getInstrument();
        if (instrument == null) {
            return GateResult.insufficient(GATE_RISK_CONTROLLED);
        }
        String status = instrument.getStatus();
        if (StrUtil.isNotBlank(status)
            && !InstrumentStatus.ACTIVE.name().equals(status)) {
            return GateResult.fail(GATE_RISK_CONTROLLED, "instrument_status:" + status);
        }
        MarketState marketState = subject.getMarketState();
        String stateCode = marketState == null ? null : marketState.getStateCode();
        if (MarketStateCode.SYSTEMIC_RISK.name().equals(stateCode)
            || MarketStateCode.LOW_LIQUIDITY.name().equals(stateCode)) {
            return GateResult.fail(GATE_RISK_CONTROLLED, "market_state:" + stateCode);
        }
        if (subject.getCounterEvidences() != null) {
            for (ResearchCounterEvidence counter : subject.getCounterEvidences()) {
                if (counter != null && CounterResponseStatus.COUNTER_ESTABLISHED.name().equals(counter.getResponseStatus())) {
                    return GateResult.fail(GATE_RISK_CONTROLLED, "COUNTER_ESTABLISHED:" + counter.getPkId());
                }
            }
        }
        return GateResult.pass(GATE_RISK_CONTROLLED, "instrument:" + instrument.getId() + ":ACTIVE");
    }
}
