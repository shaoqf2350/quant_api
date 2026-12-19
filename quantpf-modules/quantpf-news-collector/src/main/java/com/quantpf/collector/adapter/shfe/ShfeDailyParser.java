package com.quantpf.collector.adapter.shfe;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 上期所日行情 JSON 解析器（正式 adapter 使用；不联网、不落库）。
 *
 * <p>样例来自 {@code kx20261218.dat}。日期优先取 {@code update_date} 前 8 位，
 * 缺失时回退 {@code report_date}；空字符串按 null，不填 0；同一
 * {@code productId+deliveryMonth+tradeDate} 去重。</p>
 */
public final class ShfeDailyParser {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final DateTimeFormatter BASIC = DateTimeFormatter.BASIC_ISO_DATE;

    private ShfeDailyParser() {
    }

    public static Page parse(String json) {
        JsonNode root;
        try {
            root = JSON.readTree(json);
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("上期所响应不是合法 JSON", ex);
        }
        LocalDate tradeDate = dateOf(root);
        JsonNode rows = root.path("o_curinstrument");
        if (!rows.isArray()) {
            throw new IllegalArgumentException("上期所 o_curinstrument 必须是数组");
        }
        Map<String, ShfeQuote> unique = new LinkedHashMap<>();
        for (JsonNode row : rows) {
            String productId = requiredText(row, "PRODUCTID");
            String deliveryMonth = requiredText(row, "DELIVERYMONTH");
            ShfeQuote quote = new ShfeQuote(
                productId,
                text(row, "PRODUCTNAME"),
                deliveryMonth,
                decimal(row, "OPENPRICE"),
                decimal(row, "HIGHESTPRICE"),
                decimal(row, "LOWESTPRICE"),
                decimal(row, "CLOSEPRICE"),
                decimal(row, "SETTLEMENTPRICE"),
                decimal(row, "VOLUME"),
                decimal(row, "OPENINTEREST"),
                decimal(row, "TURNOVER"),
                tradeDate);
            unique.putIfAbsent(productId + "|" + deliveryMonth + "|" + tradeDate, quote);
        }
        return new Page(tradeDate, new ArrayList<>(unique.values()));
    }

    private static LocalDate dateOf(JsonNode root) {
        String update = text(root, "update_date");
        String report = text(root, "report_date");
        String raw = update != null && update.length() >= 8 ? update.substring(0, 8) : report;
        if (raw == null || !raw.matches("\\d{8}")) {
            throw new IllegalArgumentException("上期所缺少合法 update_date/report_date");
        }
        return LocalDate.parse(raw, BASIC);
    }

    private static String requiredText(JsonNode row, String field) {
        String value = text(row, field);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("上期所缺少字段：" + field);
        }
        return value;
    }

    private static String text(JsonNode row, String field) {
        JsonNode node = row.path(field);
        return node.isMissingNode() || node.isNull() ? null : node.asText();
    }

    private static BigDecimal decimal(JsonNode row, String field) {
        String value = text(row, field);
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("上期所字段不是数字：" + field, ex);
        }
    }

    /** 一个交易日的解析结果。 */
    public record Page(LocalDate tradeDate, List<ShfeQuote> quotes) {
    }

    /** 单合约行情；空字符串按 null（不填 0）。 */
    public record ShfeQuote(String productId, String productName, String deliveryMonth,
                            BigDecimal openPrice, BigDecimal highPrice, BigDecimal lowPrice,
                            BigDecimal closePrice, BigDecimal settlementPrice,
                            BigDecimal volume, BigDecimal openInterest, BigDecimal turnover,
                            LocalDate tradeDate) {
    }
}
