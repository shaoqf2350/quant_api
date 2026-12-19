package com.quantpf.research.data.tushare;

import com.quantpf.domain.entity.MarketBar;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tushare 返回字段 → 实体字段映射（不做 SQL 拼列）。
 *
 * <p>单位换算（必须）：Tushare daily 的 {@code vol} 单位是「手」、{@code amount} 单位是「千元」；
 * 库里 {@code volume}/{@code turnover} 语义是「股」/「元」，故
 * volume = vol × 100，turnover = amount × 1000。不换算不会报错，但会静默错 100×/1000×。</p>
 */
@Component
public class TushareFieldMapper {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    /** 兼容 Tushare items[] 位置数组：按 fields[] 名建对象。 */
    public MarketBar toMarketBar(JsonNode fields, JsonNode item, long instrumentId, LocalDateTime fetchedAt) {
        tools.jackson.databind.node.ObjectNode node = tools.jackson.databind.node.JsonNodeFactory.instance
            .objectNode();
        for (int i = 0; i < fields.size() && i < item.size(); i++) {
            node.put(fields.get(i).asString(), item.get(i).asString());
        }
        return toMarketBar(node, instrumentId, fetchedAt);
    }

    /**
     * daily 行 → MarketBar（含 turnoverRate/availableAt/adjustFlag）。
     *
     * @param row          Tushare 行
     * @param instrumentId 本地标的 ID
     * @param fetchedAt    本次拉取时刻（UTC）
     * @return 实体
     */
    public MarketBar toMarketBar(JsonNode row, long instrumentId, LocalDateTime fetchedAt) {
        MarketBar bar = new MarketBar();
        bar.setInstrumentId(instrumentId);
        bar.setTimeframe("DAY");
        String tradeDate = text(row, "trade_date");
        LocalDate date = tradeDate == null ? null : LocalDate.parse(tradeDate, DATE);
        bar.setBarTime(date == null ? null : date.atStartOfDay());
        bar.setOpenPrice(decimal(row, "open"));
        bar.setHighPrice(decimal(row, "high"));
        bar.setLowPrice(decimal(row, "low"));
        bar.setClosePrice(decimal(row, "close"));
        bar.setVolume(scale(decimal(row, "vol"), 100));
        bar.setTurnover(scale(decimal(row, "amount"), 1000));
        bar.setTurnoverRate(decimal(row, "turnover_rate"));
        bar.setAdjustFlag("none");
        bar.setAvailableAt(fetchedAt);
        bar.setCreatedAt(fetchedAt);
        bar.setSource("tushare");
        return bar;
    }

    /**
     * stock_basic/index_basic 行 → 最小 instrument 描述（不落库；建标的是 DATA-06）。
     *
     * @param row Tushare 行
     * @return 字段表
     */
    public Map<String, Object> toInstrument(JsonNode row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("instrumentCode", text(row, "symbol"));
        map.put("name", text(row, "name"));
        map.put("exchange", text(row, "exchange"));
        map.put("listDate", text(row, "list_date"));
        map.put("assetClass", "INDEX".equals(text(row, "market")) ? "INDEX" : "STOCK");
        return map;
    }

    /**
     * trade_cal 行 → 日历日。
     *
     * @param row Tushare 行
     * @return 字段表
     */
    public Map<String, Object> toCalendarDay(JsonNode row) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("tradeDate", text(row, "cal_date"));
        map.put("isOpen", "1".equals(text(row, "is_open")));
        map.put("previousTradeDate", text(row, "pretrade_date"));
        return map;
    }

    /**
     * daily_basic 行 → 每日盘口快照（含 pe_ttm / pb / turnover_rate / turnover_rate_f / dv_ratio / total_mv）。
     *
     * @param row          Tushare daily_basic 行
     * @param instrumentId 本地标的 ID
     * @param fetchedAt    拉取时刻（UTC）
     * @return 快照字段映射（缺失字段保持 null，禁止填 0）
     */
    public Map<String, Object> toMarketSnapshot(JsonNode row, long instrumentId, LocalDateTime fetchedAt) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("instrumentId", instrumentId);
        String tradeDate = text(row, "trade_date");
        map.put("tradeDate", tradeDate == null ? null : LocalDate.parse(tradeDate, DATE));
        map.put("pe", decimal(row, "pe"));
        map.put("peTtm", decimal(row, "pe_ttm"));
        map.put("pb", decimal(row, "pb"));
        map.put("turnoverRate", decimal(row, "turnover_rate"));
        map.put("turnoverRateF", decimal(row, "turnover_rate_f"));
        map.put("dvRatio", decimal(row, "dv_ratio"));
        map.put("dvTtm", decimal(row, "dv_ttm"));
        map.put("totalMv", decimal(row, "total_mv"));
        map.put("circMv", decimal(row, "circ_mv"));
        map.put("availableAt", fetchedAt);
        return map;
    }

    private static BigDecimal scale(BigDecimal value, int factor) {
        return value == null ? null : value.multiply(BigDecimal.valueOf(factor));
    }

    private static String text(JsonNode row, String field) {
        JsonNode node = row.path(field);
        return node == null || node.isMissingNode() || node.isNull() ? null : node.asString();
    }

    private static BigDecimal decimal(JsonNode row, String field) {
        String value = text(row, field);
        return value == null || value.isBlank() ? null : new BigDecimal(value);
    }
}