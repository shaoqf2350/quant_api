package com.quantpf.research.screening;

import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketState;
import com.quantpf.domain.entity.QuantFeatureSnapshot;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.entity.ResearchCounterEvidence;
import com.quantpf.domain.entity.ResearchEvent;
import com.quantpf.domain.entity.ResearchPrediction;
import com.quantpf.domain.entity.ResearchThesis;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 筛选主体（一次筛选中单个被评估对象的研究数据包）。
 *
 * <p>由 {@code collectSubjects} 钩子收集基础身份，{@link AbstractEntryScreening} 批量预载
 * 研究链数据（claims/thesis/predictions/counterEvidences，防 N+1），供硬门禁与评分读取。
 * 所有字段皆可为空——空即「数据缺失」，由门禁/评分如实标记，不得伪造默认值。</p>
 *
 * @author QuantPF
 */
@Data
public class ScreeningSubject {

    /** 主体类型（SubjectType 枚举名：MATERIAL/MARKET_DATA/INSTRUMENT/CALENDAR） */
    private String subjectType;

    /** 主体引用（标的 pk / 材料 pk / 事件 pk 等，非空） */
    private Long subjectRef;

    /** 模块一标的身份（未解析为 null → 门禁 SUBJECT_UNRESOLVED） */
    private InstrumentEntity instrument;

    /** 资产类型（ResearchAssetType 枚举名 STOCK/FUTURES/SPOT；不可推导为 null） */
    private String assetType;

    /** 研究方向（LONG/SHORT/NEUTRAL；来自事件方向或预测方向的确定性归一，未知为 null） */
    private String direction;

    /** 研究周期（ResearchPeriod 枚举名 SHORT/MEDIUM/LONG；由预测周期确定性映射，未知为 null） */
    private String researchPeriod;

    /** 来源研究事件（仅事件新闻入口） */
    private ResearchEvent researchEvent;

    /** 量价特征快照（仅量价入口/可得时） */
    private QuantFeatureSnapshot featureSnapshot;

    /** 最新市场状态（按标的批量预载；可为 null → 风险门禁按无重大风险标记处理但留痕） */
    private MarketState marketState;

    /** 关联事实主张（按 subjectRef 批量预载；可为空列表） */
    private List<ResearchClaim> claims = new ArrayList<>();

    /** 关联研究解释（来自 claim.thesisId 或 event.thesisId；可为 null） */
    private ResearchThesis thesis;

    /** 关联条件式预测（按 thesisId 批量预载；可为空列表） */
    private List<ResearchPrediction> predictions = new ArrayList<>();

    /** 关联反方研究（按 thesisId/claimId 批量预载；可为空列表） */
    private List<ResearchCounterEvidence> counterEvidences = new ArrayList<>();

    /** 主体最近可得数据时点（事件/主张/快照时间的最大值；null=完全无数据 → 新鲜度门禁 DATA_INSUFFICIENT） */
    private LocalDateTime latestDataTime;

    /**
     * 有效研究方向：自身方向优先，缺失时取首个预测方向（确定性推导，不采信 AI 文本）。
     *
     * @return LONG/SHORT/NEUTRAL；无法推导返回 null
     */
    public String resolvedDirection() {
        if (direction != null && !direction.isBlank()) {
            return direction;
        }
        if (predictions != null) {
            for (ResearchPrediction prediction : predictions) {
                if (prediction != null && prediction.getDirection() != null && !prediction.getDirection().isBlank()) {
                    return prediction.getDirection();
                }
            }
        }
        return null;
    }

    /**
     * 有效研究周期：自身周期优先，缺失时由首个预测周期确定性映射（含 Y→LONG / 含 M→MEDIUM / 其余→SHORT）。
     *
     * @return SHORT/MEDIUM/LONG；无法推导返回 null
     */
    public String resolvedPeriod() {
        if (researchPeriod != null && !researchPeriod.isBlank()) {
            return researchPeriod;
        }
        if (predictions != null) {
            for (ResearchPrediction prediction : predictions) {
                String horizon = prediction == null ? null : prediction.getForecastHorizon();
                if (horizon != null && !horizon.isBlank()) {
                    return com.quantpf.research.support.ResearchHorizons.period(horizon);
                }
            }
        }
        return null;
    }
}
