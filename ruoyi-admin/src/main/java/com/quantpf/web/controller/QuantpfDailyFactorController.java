package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.hutool.core.util.IdUtil;
import com.quantpf.research.factor.DailyFactorCalculator;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.core.utils.StringUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.LocalDate;
import java.util.*;

/**
 * 日线核心技术因子控制器（Step 2B / REQ-06：MA5/10/20/60、MACD、KDJ）。
 */
@Slf4j
@Tag(name = "日线技术因子", description = "MA5/10/20/60、MACD、KDJ 计算与查询")
@RestController
@RequestMapping("/api/quant/factor/daily")
@RequiredArgsConstructor
public class QuantpfDailyFactorController {

    private final JdbcTemplate jdbcTemplate;

    @SaCheckPermission("quant:factor:list")
    @Operation(summary = "分页查询日线技术因子")
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) Long instrumentId,
                                       @RequestParam(required = false) String tradeDateStart,
                                       @RequestParam(required = false) String tradeDateEnd,
                                       @RequestParam(defaultValue = "1") int pageNum,
                                       @RequestParam(defaultValue = "10") int pageSize) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 100);
        int offset = (safePage - 1) * safeSize;

        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (instrumentId != null) {
            where.append(" AND f.instrument_id = ?");
            args.add(instrumentId);
        }
        if (StringUtils.isNotBlank(tradeDateStart)) {
            where.append(" AND f.trade_date >= ?");
            args.add(tradeDateStart.trim());
        }
        if (StringUtils.isNotBlank(tradeDateEnd)) {
            where.append(" AND f.trade_date <= ?");
            args.add(tradeDateEnd.trim());
        }

        Long total = jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM quantpf_daily_factor f" + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add(offset);

        List<Map<String, Object>> rows = jdbcTemplate.queryForList(
            "SELECT f.pk_id AS pkId, f.instrument_id AS instrumentId, i.instrument_code AS instrumentCode, " +
            "i.instrument_name AS instrumentName, f.trade_date AS tradeDate, " +
            "f.ma5, f.ma10, f.ma20, f.ma60, f.macd_dif AS macdDif, f.macd_dea AS macdDea, " +
            "f.macd_hist AS macdHist, f.kdj_k AS kdjK, f.kdj_d AS kdjD, f.kdj_j AS kdjJ, f.calc_version AS calcVersion " +
            "FROM quantpf_daily_factor f LEFT JOIN quantpf_instrument i ON i.pk_id = f.instrument_id" +
            where + " ORDER BY f.trade_date DESC, f.pk_id DESC LIMIT ? OFFSET ?",
            pageArgs.toArray());

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total == null ? 0L : total);
        return R.ok(result);
    }

    @SaCheckPermission("quant:factor:compute")
    @Operation(summary = "按日线行情重算技术因子")
    @PostMapping("/recompute")
    public R<Map<String, Object>> recompute(@RequestBody(required = false) Map<String, Object> body) {
        long startMs = System.currentTimeMillis();
        List<Long> instrumentIds = new ArrayList<>();
        if (body != null && body.get("instrumentIds") instanceof List<?> rawList) {
            for (Object o : rawList) {
                if (o != null) {
                    instrumentIds.add(Long.parseLong(String.valueOf(o)));
                }
            }
        }
        if (instrumentIds.isEmpty()) {
            instrumentIds = jdbcTemplate.queryForList(
                "SELECT DISTINCT instrument_id FROM quantpf_market_bar WHERE timeframe = 'DAY'", Long.class);
        }

        int computedRows = 0;
        int skippedInstruments = 0;
        for (Long instId : instrumentIds) {
            List<Map<String, Object>> barRows = jdbcTemplate.queryForList(
                "SELECT DATE(bar_time) AS trade_date, high_price, low_price, close_price " +
                "FROM quantpf_market_bar WHERE instrument_id = ? AND timeframe = 'DAY' ORDER BY bar_time ASC",
                instId);
            if (barRows.isEmpty()) {
                skippedInstruments++;
                continue;
            }
            List<DailyFactorCalculator.BarInput> inputs = new ArrayList<>(barRows.size());
            for (Map<String, Object> row : barRows) {
                Object td = row.get("trade_date");
                LocalDate date = td instanceof Date d ? d.toLocalDate() : LocalDate.parse(String.valueOf(td));
                inputs.add(new DailyFactorCalculator.BarInput(
                    date,
                    toDecimal(row.get("high_price")),
                    toDecimal(row.get("low_price")),
                    toDecimal(row.get("close_price"))
                ));
            }
            List<DailyFactorCalculator.FactorOutput> outputs = DailyFactorCalculator.calculate(inputs);
            for (DailyFactorCalculator.FactorOutput out : outputs) {
                int updated = jdbcTemplate.update(
                    "UPDATE quantpf_daily_factor SET ma5=?, ma10=?, ma20=?, ma60=?, " +
                    "macd_dif=?, macd_dea=?, macd_hist=?, kdj_k=?, kdj_d=?, kdj_j=?, update_time=UTC_TIMESTAMP(3) " +
                    "WHERE instrument_id=? AND trade_date=?",
                    out.ma5(), out.ma10(), out.ma20(), out.ma60(),
                    out.macdDif(), out.macdDea(), out.macdHist(),
                    out.kdjK(), out.kdjD(), out.kdjJ(),
                    instId, Date.valueOf(out.tradeDate()));
                if (updated == 0) {
                    jdbcTemplate.update(
                        "INSERT INTO quantpf_daily_factor (pk_id, instrument_id, trade_date, ma5, ma10, ma20, ma60, " +
                        "macd_dif, macd_dea, macd_hist, kdj_k, kdj_d, kdj_j, calc_version, create_time, update_time) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'v1', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))",
                        IdUtil.getSnowflakeNextId(), instId, Date.valueOf(out.tradeDate()),
                        out.ma5(), out.ma10(), out.ma20(), out.ma60(),
                        out.macdDif(), out.macdDea(), out.macdHist(),
                        out.kdjK(), out.kdjD(), out.kdjJ());
                }
                computedRows++;
            }
        }

        long elapsedMs = System.currentTimeMillis() - startMs;
        log.info("daily_factor recomputed instrumentCount={} computedRows={} skippedInstruments={} elapsedMs={}",
            instrumentIds.size(), computedRows, skippedInstruments, elapsedMs);

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("instrumentCount", instrumentIds.size());
        summary.put("computedRows", computedRows);
        summary.put("skippedInstruments", skippedInstruments);
        summary.put("elapsedMs", elapsedMs);
        return R.ok(summary);
    }

    private static BigDecimal toDecimal(Object o) {
        if (o == null) {
            return null;
        }
        return o instanceof BigDecimal bd ? bd : new BigDecimal(String.valueOf(o));
    }
}
