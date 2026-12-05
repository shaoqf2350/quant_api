package com.quantpf.research.seminar;

import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Set;

import static com.quantpf.research.seminar.SeminarModels.*;
import static com.quantpf.research.seminar.SeminarErrors.invalid;

/** Supported local factor definitions. This evaluator has no writes, order or candidate-discovery dependencies. */
@Component
public final class SeminarFactorEvaluator {
    public static final String VOLUME_PERCENTILE = "stock.volume_percentile";
    public static final String VERSION = "volume-percentile-v1";
    private static final Set<String> OPERATORS = Set.of("EQ", "NE", "GT", "GTE", "LT", "LTE", "BETWEEN", "IN");
    private static final BigDecimal MAX = BigDecimal.ONE;

    public enum Result { PASS, REJECT, DEFER }

    void validate(Filters filters) {
        if (filters.conditions().isEmpty()) throw invalid("至少填写一项初筛条件");
        for (Condition c : filters.conditions()) {
            if (!VOLUME_PERCENTILE.equals(c.factorCode()) || !VERSION.equals(c.ruleVersion()) || !"DAY".equals(c.timeframe())
                || !OPERATORS.contains(c.operator())) {
                throw new ServiceException("该因子/版本/周期未接入；目前仅支持日线成交量分位", SeminarErrors.UNSUPPORTED);
            }
            if (c.values().stream().anyMatch(v -> v.signum() < 0 || v.compareTo(MAX) > 0)
                || ("BETWEEN".equals(c.operator()) && c.values().getFirst().compareTo(c.values().getLast()) > 0)) {
                throw invalid("成交量分位阈值须在 [0,1]，区间下界不得超过上界");
            }
        }
    }

    Result evaluate(Filters filters, BigDecimal value) {
        if (value == null || value.signum() < 0 || value.compareTo(MAX) > 0) return Result.DEFER;
        boolean pass = "OR".equals(filters.logic())
            ? filters.conditions().stream().anyMatch(c -> matches(c, value))
            : filters.conditions().stream().allMatch(c -> matches(c, value));
        return pass ? Result.PASS : Result.REJECT;
    }

    private static boolean matches(Condition c, BigDecimal value) {
        int order = value.compareTo(c.values().getFirst());
        return switch (c.operator()) {
            case "EQ" -> order == 0;
            case "NE" -> order != 0;
            case "GT" -> order > 0;
            case "GTE" -> order >= 0;
            case "LT" -> order < 0;
            case "LTE" -> order <= 0;
            case "BETWEEN" -> order >= 0 && value.compareTo(c.values().getLast()) <= 0;
            case "IN" -> c.values().stream().anyMatch(v -> v.compareTo(value) == 0);
            default -> throw invalid("filters.operator");
        };
    }
}
