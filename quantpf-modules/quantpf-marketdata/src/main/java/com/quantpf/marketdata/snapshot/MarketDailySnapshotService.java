package com.quantpf.marketdata.snapshot;

import cn.hutool.core.lang.Snowflake;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 每日收盘快照落库（P9）。
 *
 * <h3>为什么要做这件事</h3>
 * <p>行情表 {@code quantpf_market_bar} 是「按标的的时序事实」，而 Agent/研究侧需要的是
 * 「某一天的市场横截面」（今天全市场谁涨谁跌、量能如何）。逐标的查时序再拼横截面既慢又容易漏，
 * 因此每个交易日收盘后固化一份横截面快照，供 D2 {@code market.snapshot} 数据集消费。</p>
 *
 * <h3>数据从哪来（不臆造字段）</h3>
 * <p>只从库内**已入库的日线**派生：{@code quantpf_market_bar} 中
 * {@code timeframe='DAY' AND DATE(bar_time)=当日} 的行。四个价格、成交量、成交额、换手率原样搬运；
 * <b>PE/PB/股息率不从任何地方猜测</b>——库内没有可信来源，就留 NULL，
 * 并在 {@code payload} 里写明派生来源，避免下游误当成真实估值数据。</p>
 *
 * <h3>幂等</h3>
 * <p>目标表唯一键 {@code uk_dataset_natural(dataset_code, market_code, natural_key, source_version)}，
 * 而 {@code natural_key = <代码>.<交易所2位>|<交易日>} 天然包含日期，
 * 因此同一天重复执行只会 UPDATE 同一行，<b>不会产生重复快照</b>。</p>
 *
 * <h3>成交额单位</h3>
 * <p>全系统统一「万元」。本服务把 {@code market_bar.turnover}（万元）原样写入
 * {@code market_snapshot.amount}，<b>不做换算</b>，并在 payload 里显式标 {@code amountUnit=万元}。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketDailySnapshotService {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");

    /** 数据集编码（与 D2 provider / 既有 2 行数据保持一致）。 */
    static final String DATASET_CODE = "market.snapshot";

    /** 派生来源标识：表明本快照由库内日线派生，不是外部估值接口。 */
    static final String SOURCE = "DERIVED_FROM_BAR";

    /** 来源接口标识。 */
    static final String SOURCE_INTERFACE = "market_bar_derived";

    /** 派生规则版本；规则变更必须递增（与唯一键联动，便于新旧并存追溯）。 */
    static final String SOURCE_VERSION = "v1";

    private final JdbcTemplate jdbc;
    private final Snowflake snowflake;
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * 快照构建结果。
     *
     * @param tradeDate 交易日（yyyy-MM-dd）
     * @param scanned   当日日线行数（候选）
     * @param written   INSERT 行数（新建快照）
     * @param updated   UPDATE 行数（已存在，刷新价格）
     * @param skipped   因标的缺失等原因跳过
     */
    public record SnapshotResult(String tradeDate, int scanned, int written, int updated, int skipped) {
        public int total() {
            return written + updated;
        }
    }

    /**
     * 构建指定交易日的收盘快照。
     *
     * @param tradeDate yyyyMMdd 或 yyyy-MM-dd；为空则取库内最新有日线的交易日
     */
    @Transactional(rollbackFor = Exception.class)
    public SnapshotResult buildDailySnapshot(String tradeDate) {
        LocalDate date = resolveTradeDate(tradeDate);
        String dash = date.format(YMD_DASH);

        List<Map<String, Object>> bars = jdbc.queryForList(
            "SELECT b.instrument_id AS instrumentId, i.instrument_code AS instrumentCode, "
                + "i.exchange_code AS exchangeCode, i.product_type AS productType, "
                + "b.open_price AS openPrice, b.high_price AS highPrice, b.low_price AS lowPrice, "
                + "b.close_price AS closePrice, b.volume AS volume, b.turnover AS turnover, "
                + "b.turnover_rate AS turnoverRate, b.source AS barSource "
                + "FROM quantpf_market_bar b JOIN quantpf_instrument i ON i.pk_id = b.instrument_id "
                + "WHERE b.timeframe = 'DAY' AND DATE(b.bar_time) = ?", dash);

        int written = 0;
        int updated = 0;
        int skipped = 0;
        for (Map<String, Object> bar : bars) {
            Long instrumentId = toLong(bar.get("instrumentId"));
            String code = str(bar.get("instrumentCode"));
            if (instrumentId == null || code == null || code.isBlank()) {
                skipped++;
                continue;
            }
            // 收盘时间：交易日 15:00（市场本地）→ UTC 07:00；可用时间与行情时间同值
            LocalDateTime utc = date.atTime(15, 0).atZone(MARKET_ZONE)
                .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
            String marketCode = marketCodeOf(str(bar.get("productType")));
            String naturalKey = code + "." + exchangeAbbr(str(bar.get("exchangeCode"))) + "|" + dash;
            String payload = payloadOf(bar, date);

            // 幂等：唯一键 (dataset_code, market_code, natural_key, source_version) 命中则更新价格
            int affected = jdbc.update(
                "INSERT INTO quantpf_market_snapshot (pk_id, dataset_code, market_code, instrument_id, "
                    + "natural_key, effective_date, as_of, available_at, source, source_interface, source_version, "
                    + "quality_status, payload, trade_date, last_price, open_price, high_price, low_price, "
                    + "close_price, volume, amount, turnover_rate, data_time, is_after_close) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS JSON),?,?,?,?,?,?,?,?,?,?,1) "
                    + "ON DUPLICATE KEY UPDATE last_price=VALUES(last_price), open_price=VALUES(open_price), "
                    + "high_price=VALUES(high_price), low_price=VALUES(low_price), "
                    + "close_price=VALUES(close_price), volume=VALUES(volume), amount=VALUES(amount), "
                    + "turnover_rate=VALUES(turnover_rate), payload=VALUES(payload), "
                    + "available_at=VALUES(available_at), update_time=UTC_TIMESTAMP(3)",
                snowflake.nextId(), DATASET_CODE, marketCode, instrumentId, naturalKey, dash, utc, utc,
                SOURCE, SOURCE_INTERFACE, SOURCE_VERSION, "READY", payload, dash,
                bar.get("closePrice"), bar.get("openPrice"), bar.get("highPrice"), bar.get("lowPrice"),
                bar.get("closePrice"), bar.get("volume"), bar.get("turnover"), bar.get("turnoverRate"), utc);
            if (affected == 1) {
                written++;
            } else {
                updated++;
            }
        }
        log.info("日频快照完成 tradeDate={} 候选={} 新增={} 更新={} 跳过={}", dash, bars.size(), written, updated, skipped);
        return new SnapshotResult(dash, bars.size(), written, updated, skipped);
    }

    /** 交易日解析：空则取库内最新有日线的日期（无数据时报错，不静默返回 0 行）。 */
    private LocalDate resolveTradeDate(String tradeDate) {
        if (tradeDate != null && !tradeDate.isBlank()) {
            String v = tradeDate.trim();
            try {
                if (v.length() == 8 && v.chars().allMatch(Character::isDigit)) {
                    return LocalDate.parse(v, YMD);
                }
                return LocalDate.parse(v, YMD_DASH);
            } catch (RuntimeException ex) {
                throw new ServiceException("交易日格式非法（yyyyMMdd 或 yyyy-MM-dd）：" + tradeDate);
            }
        }
        String latest = jdbc.queryForObject(
            "SELECT MAX(DATE(bar_time)) FROM quantpf_market_bar WHERE timeframe = 'DAY'", String.class);
        if (latest == null || latest.isBlank()) {
            throw new ServiceException("库内没有任何日线数据，无法确定快照交易日");
        }
        return LocalDate.parse(latest, YMD_DASH);
    }

    /** 产品类型 → 市场编码（与既有 a_share 命名对齐）。public 以便单测直接验算映射。 */
    public static String marketCodeOf(String productType) {
        if (productType == null) {
            return "other";
        }
        return switch (productType.toUpperCase()) {
            case "STOCK", "FUND", "ETF" -> "a_share";
            case "INDEX" -> "index";
            case "FUTURE", "FUTURES" -> "futures";
            default -> "other";
        };
    }

    /** 交易所 → 2 位缩写（与既有 natural_key `000001.SZ` 格式对齐）。public 以便单测直接验算。 */
    public static String exchangeAbbr(String exchangeCode) {
        if (exchangeCode == null) {
            return "XX";
        }
        return switch (exchangeCode.toUpperCase()) {
            case "SSE" -> "SH";
            case "SZSE" -> "SZ";
            case "BSE" -> "BJ";
            default -> exchangeCode.toUpperCase();
        };
    }

    /** payload：只放来源说明，绝不放"看起来像估值"的假数据。 */
    private String payloadOf(Map<String, Object> bar, LocalDate date) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("derivedFrom", "quantpf_market_bar");
        p.put("barSource", str(bar.get("barSource")));
        p.put("tradeDate", date.format(YMD_DASH));
        p.put("amountUnit", "万元");
        p.put("note", "收盘快照：四价/量/额由库内日线派生；PE/PB/股息率库内无可信来源，留空不猜");
        return json.writeValueAsString(p);
    }

    private static Long toLong(Object v) {
        if (v == null) {
            return null;
        }
        if (v instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.valueOf(Objects.toString(v).trim());
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private static String str(Object v) {
        return v == null ? null : Objects.toString(v, null);
    }
}
