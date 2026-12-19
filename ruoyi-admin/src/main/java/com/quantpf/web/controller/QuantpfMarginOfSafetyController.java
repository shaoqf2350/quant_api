package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.research.factor.MarginOfSafetyEvaluator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.*;

/**
 * “安全边际”三段式筛选控制器（Step 2B / REQ-07）。
 */
@Slf4j
@Tag(name = "安全边际初筛", description = "定量初筛（PE历史分位<30% 且 股息率>3%）+ 行业PE中位数横向校验")
@RestController
@RequestMapping("/api/quant/research/candidate")
@RequiredArgsConstructor
public class QuantpfMarginOfSafetyController {

    private final JdbcTemplate jdbcTemplate;

    @SaCheckPermission("quant:research:candidate:list")
    @Operation(summary = "执行安全边际初筛与行业横向校验")
    @PostMapping("/margin-of-safety")
    public R<Map<String, Object>> screen(@RequestBody(required = false) Map<String, Object> body) {
        long startMs = System.currentTimeMillis();
        MarginOfSafetyEvaluator.Params defaults = MarginOfSafetyEvaluator.Params.defaults();
        BigDecimal pePctMax = decimalOr(body == null ? null : body.get("pePercentileMax"), defaults.pePercentileMax());
        BigDecimal dvMin = decimalOr(body == null ? null : body.get("dvRatioMin"), defaults.dvRatioMin());
        int minHistoryDays = intOr(body == null ? null : body.get("minHistoryDays"), defaults.minHistoryDays());
        int minIndustryPeers = intOr(body == null ? null : body.get("minIndustryPeers"), defaults.minIndustryPeers());
        String tradeDate = body != null && body.get("tradeDate") != null ? String.valueOf(body.get("tradeDate")).trim() : null;

        if (StringUtils.isBlank(tradeDate)) {
            tradeDate = jdbcTemplate.queryForObject("SELECT MAX(trade_date) FROM quantpf_market_snapshot", String.class);
        }

        List<Map<String, Object>> instRows = jdbcTemplate.queryForList(
            "SELECT i.pk_id AS instrument_id, i.instrument_code, i.instrument_name, " +
            "t.code AS industry_code, t.name AS industry_name " +
            "FROM quantpf_instrument i " +
            "LEFT JOIN quantpf_instrument_taxonomy it ON it.instrument_id = i.pk_id AND it.taxonomy_type = 'INDUSTRY' AND it.is_primary = 1 " +
            "LEFT JOIN quantpf_taxonomy t ON t.pk_id = it.taxonomy_id " +
            "WHERE i.status = 'ACTIVE' AND i.asset_class = 'STOCK'");

        Map<Long, List<BigDecimal>> historyMap = new HashMap<>();
        List<Map<String, Object>> allSnap = jdbcTemplate.queryForList(
            "SELECT instrument_id, COALESCE(pe_ttm, CAST(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.pe')) AS DECIMAL(16,6))) AS pe_val " +
            "FROM quantpf_market_snapshot" + (StringUtils.isNotBlank(tradeDate) ? " WHERE trade_date <= ?" : ""),
            StringUtils.isNotBlank(tradeDate) ? new Object[]{tradeDate} : new Object[]{});
        for (Map<String, Object> row : allSnap) {
            BigDecimal pe = toDecimal(row.get("pe_val"));
            if (pe != null && pe.compareTo(BigDecimal.ZERO) > 0) {
                long id = ((Number) row.get("instrument_id")).longValue();
                historyMap.computeIfAbsent(id, k -> new ArrayList<>()).add(pe);
            }
        }

        Map<Long, Map<String, Object>> currentSnapMap = new HashMap<>();
        if (StringUtils.isNotBlank(tradeDate)) {
            List<Map<String, Object>> curRows = jdbcTemplate.queryForList(
                "SELECT instrument_id, COALESCE(pe_ttm, CAST(JSON_UNQUOTE(JSON_EXTRACT(payload, '$.pe')) AS DECIMAL(16,6))) AS pe_val, " +
                "dv_ratio FROM quantpf_market_snapshot WHERE trade_date = ?", tradeDate);
            for (Map<String, Object> row : curRows) {
                currentSnapMap.put(((Number) row.get("instrument_id")).longValue(), row);
            }
        }

        List<MarginOfSafetyEvaluator.CandidateInput> inputs = new ArrayList<>(instRows.size());
        for (Map<String, Object> inst : instRows) {
            long id = ((Number) inst.get("instrument_id")).longValue();
            Map<String, Object> snap = currentSnapMap.get(id);
            inputs.add(new MarginOfSafetyEvaluator.CandidateInput(
                id,
                String.valueOf(inst.get("instrument_code")),
                String.valueOf(inst.get("instrument_name")),
                snap == null ? null : toDecimal(snap.get("pe_val")),
                snap == null ? null : toDecimal(snap.get("dv_ratio")),
                historyMap.getOrDefault(id, List.of()),
                inst.get("industry_code") == null ? null : String.valueOf(inst.get("industry_code")),
                inst.get("industry_name") == null ? null : String.valueOf(inst.get("industry_name"))
            ));
        }

        List<MarginOfSafetyEvaluator.CandidateResult> evaluated = MarginOfSafetyEvaluator.evaluate(
            inputs, new MarginOfSafetyEvaluator.Params(pePctMax, dvMin, minHistoryDays, minIndustryPeers));

        long passCount = evaluated.stream().filter(r -> "PASS".equals(r.resultType())).count();
        long rejectCount = evaluated.stream().filter(r -> "REJECT".equals(r.resultType())).count();
        long deferCount = evaluated.stream().filter(r -> "DEFER".equals(r.resultType())).count();
        long elapsedMs = System.currentTimeMillis() - startMs;

        log.info("margin_of_safety_screen tradeDate={} totalCount={} passCount={} rejectCount={} deferCount={} elapsedMs={}",
            tradeDate, evaluated.size(), passCount, rejectCount, deferCount, elapsedMs);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("tradeDate", tradeDate);
        res.put("totalCount", evaluated.size());
        res.put("passCount", passCount);
        res.put("rejectCount", rejectCount);
        res.put("deferCount", deferCount);
        res.put("items", evaluated);
        return R.ok(res);
    }

    private static BigDecimal toDecimal(Object o) {
        if (o == null || "null".equalsIgnoreCase(String.valueOf(o))) {
            return null;
        }
        return o instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(o));
    }

    private static BigDecimal decimalOr(Object o, BigDecimal fallback) {
        BigDecimal d = toDecimal(o);
        return d == null ? fallback : d;
    }

    private static int intOr(Object o, int fallback) {
        if (o == null) {
            return fallback;
        }
        return o instanceof Number n ? n.intValue() : Integer.parseInt(String.valueOf(o));
    }
}
