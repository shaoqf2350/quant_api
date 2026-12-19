package com.quantpf.research.data.provider;

import com.quantpf.research.data.spi.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * D5 market.context：契约 §5.10.6 六键（benchmark/sector/symbolReturns/excessReturns/breadth/volatility）。
 * 只读本地表；任一为 null → PARTIAL；全为 null → NOT_READY。
 */
@Component
public class MarketContextProvider implements AgentDatasetProvider {

    private static final Logger LOG = LoggerFactory.getLogger(MarketContextProvider.class);

    private static final String DEFAULT_BENCHMARK = "000300";

    private final JdbcTemplate jdbc;

    public MarketContextProvider() {
        this.jdbc = null;
    }

    @org.springframework.beans.factory.annotation.Autowired
    public MarketContextProvider(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public String datasetName() {
        return "market.context";
    }

    @Override
    public String datasetRef() {
        return "D5";
    }

    @Override
    public Set<String> supportedMarkets() {
        return Set.of("a_share");
    }

    @Override
    public ReadinessProbe probe(ProbeContext context) {
        try {
            String asOf = context == null || context.analysisDate() == null || context.analysisDate().isBlank()
                ? "9999-12-31 23:59:59" : context.analysisDate() + " 23:59:59";
            Long benchmarkId = benchmarkInstrumentId(DEFAULT_BENCHMARK);
            if (benchmarkId == null) {
                return ReadinessProbe.notReady("本地无基准指数数据");
            }
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT COUNT(*) c, MIN(bar_time) mn, MAX(bar_time) mx
                FROM quantpf_market_bar WHERE instrument_id=? AND timeframe='DAY'
                AND COALESCE(available_at,created_at)<=?
                """, benchmarkId, asOf);
            long count = ((Number) row.get("c")).longValue();
            if (count == 0) {
                return ReadinessProbe.notReady("本地无基准指数数据（0 行）");
            }
            return ReadinessProbe.ready(asLocalDate(row.get("mn")), asLocalDate(row.get("mx")), count, null);
        } catch (RuntimeException ex) {
            return ReadinessProbe.notReady("基准指数探针失败：" + ex.getClass().getSimpleName());
        }
    }

    private static java.time.LocalDate asLocalDate(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof java.time.LocalDate ld) {
            return ld;
        }
        if (value instanceof java.time.LocalDateTime ldt) {
            return ldt.toLocalDate();
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime().toLocalDate();
        }
        return java.time.LocalDate.parse(String.valueOf(value).substring(0, 10));
    }

    @Override
    public ProviderSlice load(AgentDataRequest request) {
        String benchmarkCode = resolveBenchmark(request);
        Long benchmarkId = benchmarkCode == null ? null : benchmarkInstrumentId(benchmarkCode);
        if (request.benchmark() != null && !request.benchmark().isBlank() && benchmarkId == null) {
            throw new DatasetInvalidParamException("本地无该基准：" + request.benchmark());
        }
        Long symbolId = instrumentId(request.symbol());
        String asOf = request.asOf() == null ? "9999-12-31 23:59:59"
            : request.asOf().replace('T', ' ').replace("Z", "");

        List<Map<String, Object>> missing = new ArrayList<>();
        Map<String, Object> benchmark = null;
        Double benchmarkReturn = null;
        if (benchmarkId != null) {
            List<BigDecimal> closes = closes(benchmarkId, asOf);
            if (closes.size() >= 2) {
                benchmarkReturn = ratio(closes.get(closes.size() - 1), closes.getFirst());
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("code", benchmarkCode);
                node.put("returns", benchmarkReturn);
                benchmark = node;
            } else {
                missing.add(entry("benchmark.returns", "基准指数窗口不足"));
            }
        } else {
            missing.add(entry("benchmark", "本地无基准指数标的"));
        }
        Double symbolReturn = null;
        if (symbolId != null) {
            List<BigDecimal> closes = closes(symbolId, asOf);
            if (closes.size() >= 2) {
                symbolReturn = ratio(closes.get(closes.size() - 1), closes.getFirst());
            } else {
                missing.add(entry("symbolReturns", "标的窗口不足"));
            }
        } else {
            missing.add(entry("symbolReturns", "本地无该标的：" + request.symbol()));
        }
        Double excess = symbolReturn == null || benchmarkReturn == null ? null : symbolReturn - benchmarkReturn;
        if (excess == null) {
            missing.add(entry("excessReturns", "基准或标的收益缺失"));
        }
        missing.add(entry("sector", "本地无行业映射"));
        missing.add(entry("breadth", "本地无全市场数据"));

        Map<String, Object> volatility = new LinkedHashMap<>();
        List<Map<String, Object>> bars = symbolId == null ? List.of() : bars(symbolId, asOf);
        Double atrPct = atrPct(bars);
        Double histVol20d = histVol20d(bars);
        Double maxDrawdown250d = maxDrawdown250d(bars);
        volatility.put("atrPct", atrPct);
        volatility.put("histVol20d", histVol20d);
        volatility.put("maxDrawdown250d", maxDrawdown250d);
        if (atrPct == null) {
            missing.add(entry("volatility.atrPct", "窗口不足"));
        }
        if (histVol20d == null) {
            missing.add(entry("volatility.histVol20d", "不足 20 根"));
        }
        if (maxDrawdown250d == null) {
            missing.add(entry("volatility.maxDrawdown250d", "不足 250 根"));
        }

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("benchmark", benchmark);
        data.put("sector", null);
        data.put("symbolReturns", symbolReturn);
        data.put("excessReturns", excess);
        data.put("breadth", null);
        data.put("volatility", volatility);
        boolean allNull = benchmark == null && symbolReturn == null && atrPct == null && histVol20d == null
            && maxDrawdown250d == null;
        List<MissingItem> items = new ArrayList<>();
        for (Map<String, Object> m : missing) {
            items.add(MissingItem.of("market.context", String.valueOf(m.get("key")),
                MissingReasonCode.EMPTY, String.valueOf(m.get("reason"))));
        }
        // NOT_READY 必须 data=null（D09 棘轮）：否则 probe=NOT_READY 与 load 非空脱节。
        return new ProviderSlice(allNull ? "NOT_READY" : "PARTIAL", allNull ? null : data,
            new SourceInfo(null, "tushare"), items, List.of(), Instant.now());
    }

    private String resolveBenchmark(AgentDataRequest request) {
        if (request.benchmark() != null && !request.benchmark().isBlank()) {
            return request.benchmark();
        }
        try {
            // 表名必须带 quantpf_ 前缀；market_code 不参与过滤（导入侧为 CN_STOCK，契约侧为 a_share）。
            List<String> mapped = jdbc.query("""
                SELECT benchmark_code FROM quantpf_reference_benchmark_map
                WHERE symbol=? ORDER BY available_at DESC LIMIT 1
                """, (rs, n) -> rs.getString(1), request.symbol());
            if (!mapped.isEmpty()) {
                return mapped.getFirst();
            }
        } catch (RuntimeException ex) {
            // 表不可用时回退默认，但必须留痕（此前静默吞噬导致表名写错整整一轮没被发现）
            LOG.warn("基准映射查询失败，回退默认基准 {}：{}", DEFAULT_BENCHMARK, ex.getMessage());
        }
        return DEFAULT_BENCHMARK;
    }

    private Long benchmarkInstrumentId(String code) {
        List<Long> ids = jdbc.query("""
            SELECT pk_id FROM quantpf_instrument WHERE instrument_code=? AND status='ACTIVE' LIMIT 1
            """, (rs, n) -> rs.getLong(1), code);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private Long instrumentId(String code) {
        if (code == null) {
            return null;
        }
        List<Long> ids = jdbc.query("""
            SELECT pk_id FROM quantpf_instrument WHERE instrument_code=? AND status='ACTIVE' LIMIT 1
            """, (rs, n) -> rs.getLong(1), code);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    private List<Map<String, Object>> bars(Long instrumentId, String asOf) {
        return jdbc.queryForList("""
            SELECT close_price,high_price,low_price FROM quantpf_market_bar
            WHERE instrument_id=? AND timeframe='DAY' AND COALESCE(available_at,created_at)<=?
            ORDER BY bar_time
            """, instrumentId, asOf);
    }

    private List<BigDecimal> closes(Long instrumentId, String asOf) {
        List<BigDecimal> closes = new ArrayList<>();
        for (Map<String, Object> row : bars(instrumentId, asOf)) {
            if (row.get("close_price") != null) {
                closes.add(new BigDecimal(String.valueOf(row.get("close_price"))));
            }
        }
        return closes;
    }

    private static Double ratio(BigDecimal last, BigDecimal first) {
        if (first.signum() == 0) {
            return null;
        }
        // 先减后除（BigDecimal 内完成），避免 divide 后 -1.0 产生 0.10000000000000009 这类二进制误差
        return last.subtract(first).divide(first, 8, RoundingMode.HALF_UP).doubleValue();
    }

    private static Double atrPct(List<Map<String, Object>> bars) {
        if (bars.size() < 15) {
            return null;
        }
        double tr = 0;
        for (int i = 1; i < bars.size(); i++) {
            double high = num(bars.get(i).get("high_price"));
            double low = num(bars.get(i).get("low_price"));
            double prevClose = num(bars.get(i - 1).get("close_price"));
            tr += Math.max(high - low, Math.max(Math.abs(high - prevClose), Math.abs(low - prevClose)));
        }
        double close = num(bars.get(bars.size() - 1).get("close_price"));
        return close == 0 ? null : tr / (bars.size() - 1) / close;
    }

    private static Double histVol20d(List<Map<String, Object>> bars) {
        if (bars.size() < 21) {
            return null;
        }
        double sum = 0;
        double sumSq = 0;
        int n = 20;
        List<Double> returns = new ArrayList<>();
        int start = bars.size() - 21;
        for (int i = start + 1; i < bars.size(); i++) {
            double prev = num(bars.get(i - 1).get("close_price"));
            double cur = num(bars.get(i).get("close_price"));
            if (prev == 0) {
                return null;
            }
            returns.add(cur / prev - 1);
        }
        for (double r : returns) {
            sum += r;
            sumSq += r * r;
        }
        double mean = sum / n;
        double var = sumSq / n - mean * mean;
        return Math.sqrt(Math.max(var, 0));
    }

    private static Double maxDrawdown250d(List<Map<String, Object>> bars) {
        if (bars.size() < 250) {
            return null;
        }
        double peak = Double.MIN_VALUE;
        double maxDd = 0;
        for (Map<String, Object> bar : bars.subList(bars.size() - 250, bars.size())) {
            double close = num(bar.get("close_price"));
            peak = Math.max(peak, close);
            if (peak > 0) {
                maxDd = Math.min(maxDd, close / peak - 1);
            }
        }
        return maxDd;
    }

    private static double num(Object value) {
        return value == null ? 0 : Double.parseDouble(String.valueOf(value));
    }

    private static Map<String, Object> entry(String key, String reason) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("key", key);
        map.put("reason", reason);
        return map;
    }
}