package com.quantpf.research.analysis;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** Immutable, deterministic research observations, never a trading or screening decision. */
public record AssetResearchResult(
    String assetType,
    String ruleVersion,
    String status,
    Map<String, Object> metrics,
    List<Finding> support,
    List<Finding> conflict,
    List<Missing> missing,
    List<Evidence> evidence,
    Map<String, Applicability> applicability,
    Map<String, DimensionScore> scores
) {
    public record Finding(String ruleId, String message, List<String> metricKeys) { }

    /** Optional observations may be missing without blocking a complete core analysis. */
    public record Missing(String ruleId, List<String> fields, String reason, boolean requiredForCore) { }

    /** Input paths refer to the authorized structuredData, not model claims or source authorization. */
    public record Evidence(String ruleId, Map<String, Object> inputs, String formula, List<String> metricKeys) { }

    public record Applicability(boolean applicable, boolean requiredForCore, String reason) { }

    /** score is null if unobserved; observedMax is coverage, not a denominator for rescaling. */
    public record DimensionScore(int maxScore, BigDecimal score, int observedMax,
                                 boolean partial, List<ScoreComponent> components) { }

    public record ScoreComponent(String ruleId, int maxScore, BigDecimal score, String note) { }
}
