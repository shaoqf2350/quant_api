package com.quantpf.research.factor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * “安全边际”三段式筛选引擎（Step 2B / REQ-07）：
 * <ol>
 *   <li>定量初筛：PE 历史分位数 &lt; pePercentileMax（默认 30%）且 股息率 &gt; dvRatioMin（默认 3.0%）；</li>
 *   <li>横向校验：标的 PE &lt; 所属主行业 PE 中位数；</li>
 *   <li>定性确认：由候选池勾选 PASS 标的，一键送入「智能投研任务（TradingAgents）」做财报与护城河调研。</li>
 * </ol>
 *
 * <p>严格边界判定（设计文档 §7）：样本不足/股息率缺失/主行业缺失均判 {@code DEFER}，严禁填 0 误杀。</p>
 */
public final class MarginOfSafetyEvaluator {

    private MarginOfSafetyEvaluator() {
    }

    public record Params(
        BigDecimal pePercentileMax,
        BigDecimal dvRatioMin,
        int minHistoryDays,
        int minIndustryPeers
    ) {
        public static Params defaults() {
            return new Params(BigDecimal.valueOf(30), BigDecimal.valueOf(3.0), 60, 3);
        }
    }

    public record CandidateInput(
        long instrumentId,
        String instrumentCode,
        String instrumentName,
        BigDecimal currentPe,
        BigDecimal currentDvRatio,
        List<BigDecimal> historicalPositivePes,
        String primaryIndustryCode,
        String primaryIndustryName
    ) {
    }

    public record CandidateResult(
        long instrumentId,
        String instrumentCode,
        String instrumentName,
        String resultType, // PASS / REJECT / DEFER
        BigDecimal currentPe,
        BigDecimal pePercentile,
        BigDecimal currentDvRatio,
        String primaryIndustryCode,
        String primaryIndustryName,
        BigDecimal industryMedianPe,
        String reason
    ) {
    }

    public static List<CandidateResult> evaluate(List<CandidateInput> inputs, Params params) {
        // 1) 按主行业聚合有效正 PE，计算各行业 PE 中位数
        Map<String, List<BigDecimal>> industryPes = new HashMap<>();
        for (CandidateInput in : inputs) {
            if (in.primaryIndustryCode() != null && !in.primaryIndustryCode().isBlank()
                && in.currentPe() != null && in.currentPe().compareTo(BigDecimal.ZERO) > 0) {
                industryPes.computeIfAbsent(in.primaryIndustryCode(), k -> new ArrayList<>()).add(in.currentPe());
            }
        }
        Map<String, BigDecimal> industryMedians = new HashMap<>();
        for (Map.Entry<String, List<BigDecimal>> e : industryPes.entrySet()) {
            if (e.getValue().size() >= params.minIndustryPeers()) {
                industryMedians.put(e.getKey(), median(e.getValue()));
            }
        }

        // 2) 逐标的执行 ① 定量初筛 + ② 行业中位数横向校验
        List<CandidateResult> results = new ArrayList<>(inputs.size());
        for (CandidateInput in : inputs) {
            BigDecimal pe = in.currentPe();
            BigDecimal dv = in.currentDvRatio();
            BigDecimal medianPe = in.primaryIndustryCode() == null ? null : industryMedians.get(in.primaryIndustryCode());

            // 规则 2：PE <= 0 或缺失 → REJECT
            if (pe == null || pe.compareTo(BigDecimal.ZERO) <= 0) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "REJECT", pe, null, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "PE为负或缺失，不满足盈利安全边际前提"
                ));
                continue;
            }

            // 规则 3：股息率缺失 → DEFER
            if (dv == null) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "DEFER", pe, null, null,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "股息率数据缺失"
                ));
                continue;
            }

            // 规则 1：PE 历史样本不足 → DEFER
            List<BigDecimal> hist = in.historicalPositivePes() == null ? List.of() : in.historicalPositivePes();
            if (hist.size() < params.minHistoryDays()) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "DEFER", pe, null, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "PE历史样本不足（当前" + hist.size() + "天，需≥" + params.minHistoryDays() + "天）"
                ));
                continue;
            }

            BigDecimal percentile = percentileRank(hist, pe);

            // 定量初筛：PE 历史分位 < pePercentileMax 且 股息率 > dvRatioMin
            if (percentile.compareTo(params.pePercentileMax()) >= 0) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "REJECT", pe, percentile, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "PE历史分位数(" + percentile + "%)未低于阈值(" + params.pePercentileMax() + "%)"
                ));
                continue;
            }
            if (dv.compareTo(params.dvRatioMin()) <= 0) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "REJECT", pe, percentile, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "股息率(" + dv + "%)未高于阈值(" + params.dvRatioMin() + "%)"
                ));
                continue;
            }

            // 规则 4：主行业缺失或同行业有效样本不足 → DEFER
            int peerCount = in.primaryIndustryCode() == null ? 0
                : industryPes.getOrDefault(in.primaryIndustryCode(), List.of()).size();
            if (in.primaryIndustryCode() == null || in.primaryIndustryCode().isBlank() || medianPe == null) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "DEFER", pe, percentile, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), null,
                    "主行业缺失或同行业有效样本不足（当前" + peerCount + "只，需≥" + params.minIndustryPeers() + "只）"
                ));
                continue;
            }

            // 横向校验：PE < 行业中位数
            if (pe.compareTo(medianPe) >= 0) {
                results.add(new CandidateResult(
                    in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                    "REJECT", pe, percentile, dv,
                    in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                    "PE(" + pe + ")不低于所属行业中位数(" + medianPe + ")，警惕行业整体高估"
                ));
                continue;
            }

            results.add(new CandidateResult(
                in.instrumentId(), in.instrumentCode(), in.instrumentName(),
                "PASS", pe, percentile, dv,
                in.primaryIndustryCode(), in.primaryIndustryName(), medianPe,
                "通过定量初筛与行业中位数校验，建议进入AI财报与护城河定性调研"
            ));
        }
        return results;
    }

    private static BigDecimal percentileRank(List<BigDecimal> hist, BigDecimal current) {
        long leCount = 0;
        for (BigDecimal v : hist) {
            if (v != null && v.compareTo(current) <= 0) {
                leCount++;
            }
        }
        return BigDecimal.valueOf(leCount)
            .multiply(BigDecimal.valueOf(100))
            .divide(BigDecimal.valueOf(hist.size()), 2, RoundingMode.HALF_UP);
    }

    private static BigDecimal median(List<BigDecimal> values) {
        List<BigDecimal> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        int n = sorted.size();
        if (n % 2 == 1) {
            return sorted.get(n / 2).setScale(4, RoundingMode.HALF_UP);
        }
        return sorted.get(n / 2 - 1).add(sorted.get(n / 2))
            .divide(BigDecimal.valueOf(2), 4, RoundingMode.HALF_UP);
    }
}
