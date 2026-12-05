package com.quantpf.research.chain;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.core.util.StrUtil;
import com.quantpf.domain.entity.AiResearchDraft;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchTask;
import com.quantpf.domain.enums.ProbabilityStatus;
import com.quantpf.domain.enums.ResearchDirection;
import com.quantpf.domain.enums.ResearchPeriod;
import com.quantpf.domain.persistence.mapper.ResearchPredictionMapper;
import com.quantpf.research.support.AuditUsers;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

/**
 * 条件式预测服务（《详设_2 代码落地指导文档》§1.5-⑧、详设2 §12.2，研究链预测层）。
 *
 * <p>红线（V5 §3.2 / 详设_2 §4.2 禁止项）：</p>
 * <ul>
 *     <li>probability_status 固定 INSUFFICIENT_SAMPLE；sample_result_ref / sample_count /
 *         confidence_interval / cost_adjusted_expectation / max_adverse_excursion 一律 NULL——
 *         概率只引用模块四验证域结果，本模块不存自算概率；</li>
 *     <li><strong>严禁把 AI 自报概率写入任何列</strong>——AI 置信度/概率仅作草稿展示，不得入库为预测统计量。</li>
 * </ul>
 *
 * @author QuantPF
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PredictionService {

    /** 列长度（落库截断） */
    private static final int HORIZON_MAX = 32;

    private final ResearchPredictionMapper predictionMapper;
    private final Snowflake snowflake;

    /**
     * 从草稿 predictionDraft 生成条件式预测（须挂在解释下）。
     *
     * @param task     研究任务（非空）
     * @param draft    AI 草稿（predictionDraft 兜底来源）
     * @param thesisId 归属解释ID（为空则跳过：预测必须挂解释）
     * @param outputs  解析后的 Dify outputs（predictionDraft 权威来源）
     * @return 预测主键；无预测草稿或未挂解释时返回 null（不硬造预测）
     */
    @Transactional(rollbackFor = Exception.class)
    public Long createFromDraft(ResearchTask task, AiResearchDraft draft, Long thesisId, Map<String, Object> outputs) {
        if (thesisId == null) {
            log.debug("无归属解释，跳过条件式预测生成，taskId={}", task.getPkId());
            return null;
        }
        Map<String, Object> prediction = JsonSafe.mapOf(outputs == null ? null : outputs.get("predictionDraft"));
        if (prediction == null) {
            prediction = JsonSafe.mapOf(draft == null ? null : draft.getPredictionDraft());
        }
        if (prediction == null || prediction.isEmpty()) {
            log.info("草稿无条件式预测主体，跳过预测生成，taskId={}，thesisId={}", task.getPkId(), thesisId);
            return null;
        }
        ResearchPrediction entity = new ResearchPrediction();
        entity.setPkId(snowflake.nextId());
        entity.setThesisId(thesisId);
        entity.setDirection(resolveDirection(prediction, task));
        entity.setForecastHorizon(resolveHorizon(prediction, task));
        // 成立/失效条件 NOT NULL：缺失时置空 JSON 数组占位，不允许硬造条件
        entity.setConditions(defaultArray(JsonSafe.toJson(prediction.get("conditions"))));
        entity.setInvalidatingConditions(defaultArray(JsonSafe.toJson(firstNonNull(
            prediction.get("invalidatingConditions"), prediction.get("falsificationConditions")))));
        entity.setExpectedPath(JsonSafe.truncate(JsonSafe.str(prediction, "expectedPath"), 2000));
        // 红线：概率相关列固定"样本不足"，全部统计量置 NULL，等待模块四验证域回填 sample_result_ref
        entity.setProbabilityStatus(ProbabilityStatus.INSUFFICIENT_SAMPLE.name());
        entity.setSampleResultRef(null);
        entity.setSampleCount(null);
        entity.setConfidenceInterval(null);
        entity.setCostAdjustedExpectation(null);
        entity.setMaxAdverseExcursion(null);
        entity.setDataSnapshotId(task.getSnapshotId());
        entity.setVersion(1);
        entity.setCreateBy(AuditUsers.currentUserOrNull());
        entity.setRemark("AI 草稿生成：样本不足，无法验证概率（禁止伪精确）");
        predictionMapper.insert(entity);
        log.info("条件式预测已生成（INSUFFICIENT_SAMPLE）：predictionId={}，thesisId={}，direction={}，horizon={}",
            entity.getPkId(), thesisId, entity.getDirection(), entity.getForecastHorizon());
        return entity.getPkId();
    }

    /**
     * 研究方向归一（研究方向语义，非订单方向）：LONG/BULLISH→LONG，SHORT/BEARISH→SHORT，其余/非法→NEUTRAL。
     */
    private String resolveDirection(Map<String, Object> prediction, ResearchTask task) {
        String raw = JsonSafe.str(firstNonNull(prediction.get("direction"), prediction.get("directionCandidate")));
        if (raw == null) {
            return ResearchDirection.NEUTRAL.name();
        }
        String upper = raw.trim().toUpperCase();
        if (ResearchDirection.LONG.name().equals(upper) || ResearchDirection.BULLISH.name().equals(upper)) {
            return ResearchDirection.LONG.name();
        }
        if (ResearchDirection.SHORT.name().equals(upper) || ResearchDirection.BEARISH.name().equals(upper)) {
            return ResearchDirection.SHORT.name();
        }
        if (!ResearchDirection.NEUTRAL.name().equals(upper)) {
            log.warn("预测方向 [{}] 非法（须为 LONG/SHORT/NEUTRAL），按 NEUTRAL 兜底，taskId={}", raw, task.getPkId());
        }
        return ResearchDirection.NEUTRAL.name();
    }

    /**
     * 预测周期：AI 提供则截断使用；缺失时按研究周期映射 v1 缺省（SHORT→20_TRADING_DAYS/MEDIUM→3M/LONG→1Y）。
     */
    private String resolveHorizon(Map<String, Object> prediction, ResearchTask task) {
        String raw = JsonSafe.str(firstNonNull(prediction.get("forecastHorizon"), prediction.get("horizon")));
        if (StrUtil.isNotBlank(raw)) {
            return JsonSafe.truncate(raw.trim(), HORIZON_MAX);
        }
        String period = task.getResearchPeriod();
        if (ResearchPeriod.SHORT.name().equals(period)) {
            return "20_TRADING_DAYS";
        }
        if (ResearchPeriod.MEDIUM.name().equals(period)) {
            return "3M";
        }
        if (ResearchPeriod.LONG.name().equals(period)) {
            return "1Y";
        }
        return "UNSPECIFIED";
    }

    private String defaultArray(String json) {
        return StrUtil.isBlank(json) ? "[]" : json;
    }

    private Object firstNonNull(Object a, Object b) {
        return a != null ? a : b;
    }
}
