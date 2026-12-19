package com.quantpf.marketdata.spot;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.marketdata.collect.ExchangeProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.Charset;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 现货 / 基差 / 库存服务（P13）。
 *
 * <h3>为什么只自动采「仓单」，不自动采「现货价」</h3>
 * <p>交易所官网提供的是<b>期货</b>侧的仓单日报（郑商所 {@code FutureDataWhsheet.txt} 实测可用），
 * 但「现货价」属于现货市场，交易所官网<b>不提供</b>。本轮不接任何来路不明的现货报价，
 * 因此：</p>
 * <ul>
 *   <li><b>仓单/库存</b>：自动采集，写入 {@code warehouse_receipt}（单位「张」，原样不换算）；</li>
 *   <li><b>现货价</b>：提供<b>手工录入</b>接口 {@link #setSpotPrice}，值由人负责；</li>
 *   <li><b>基差</b>：仅当「现货价 + 期货价」同时存在时才算 {@code basis = spot - futures}，
 *       缺一则留 NULL——<b>绝不用 0 或猜测值填充</b>。</li>
 * </ul>
 *
 * <h3>落库表</h3>
 * <p>复用既有 {@code quantpf_futures_supply_demand}（详设 §5.8 之外的历史表，含
 * {@code spot_price}/{@code futures_price}/{@code basis}/{@code warehouse_receipt} 字段），
 * <b>不新建表、不自创字段</b>。幂等由唯一键
 * {@code (dataset_code, market_code, natural_key, source_version)} 保证。</p>
 *
 * <h3>基差口径</h3>
 * <p>{@code basis = spotPrice - futuresPrice}（正=现货升水，负=现货贴水），
 * 两者必须<b>同品种同交易日</b>且单位一致（元/吨）。期货价取该品种 9999 主连当日收盘。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SpotBasisInventoryService {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Shanghai");

    /** 数据集编码（与既有 dataset_* 命名风格一致）。 */
    static final String DATASET_CODE = "futures.supply_demand";
    static final String MARKET_CODE = "CN_FUTURES";
    static final String SOURCE_CZCE_WH = "CZCE_WH";
    static final String SOURCE_INTERFACE = "czce_whsheet";
    static final String SOURCE_VERSION = "v1";

    /** 郑商所仓单日报模板。 */
    private static final String CZCE_WH_URL =
        "https://www.czce.com.cn/cn/DFSStaticFiles/Future/{yyyy}/{date}/FutureDataWhsheet.txt";

    private final JdbcTemplate jdbc;
    private final Snowflake snowflake;
    private final ExchangeProperties exchangeProps;
    private final JsonMapper json = JsonMapper.builder().build();
    private final HttpClient http = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .followRedirects(HttpClient.Redirect.NORMAL)
        .build();

    /** 采集结果。 */
    public record CollectResult(String tradeDate, int products, int written, int updated,
                                int skipped, List<String> details) {
    }

    /** 基差重算结果。 */
    public record BasisResult(int scanned, int computed, int stillNull) {
    }

    // ------------------------------------------------------------ 采集仓单

    /**
     * 采集郑商所仓单日报并写入 {@code quantpf_futures_supply_demand}。
     *
     * @param tradeDate yyyyMMdd 或 yyyy-MM-dd；空则取今天
     */
    @Transactional(rollbackFor = Exception.class)
    public CollectResult collectCzceWarehouseReceipt(String tradeDate) {
        LocalDate date = resolveDate(tradeDate);
        String ymd = date.format(YMD);
        String url = CZCE_WH_URL.replace("{yyyy}", String.valueOf(date.getYear())).replace("{date}", ymd);
        throttle();
        String text;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(40))
                .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)")
                .GET().build();
            HttpResponse<byte[]> resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() != 200) {
                throw new ServiceException("郑商所仓单日报返回 HTTP " + resp.statusCode() + "（可能非交易日或尚未发布）");
            }
            // 编码自动识别：实测 2026-12-11 的文件是 **UTF-8**（按 GBK 解会出现 441 个替换符、
            // 「品种」二字完全错位，导致解析出 0 个品种）。这里按替换符多少择优，避免写死编码。
            text = decodeBest(resp.body());
        } catch (ServiceException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new ServiceException("拉取郑商所仓单日报失败：" + ex.getMessage());
        }

        CzceWarehouseParser.ParseResult parsed = CzceWarehouseParser.parse(text);
        if (parsed.products().isEmpty()) {
            throw new ServiceException("郑商所仓单日报解析后无任何品种（文件格式可能已变更）");
        }
        int written = 0;
        int updated = 0;
        int skipped = 0;
        List<String> details = new ArrayList<>();
        for (Map.Entry<String, CzceWarehouseParser.ProductReceipt> e : parsed.products().entrySet()) {
            String product = e.getKey();
            CzceWarehouseParser.ProductReceipt receipt = e.getValue();
            Long instrumentId = mainContinuousInstrumentId(product);
            if (instrumentId == null) {
                skipped++;
                details.add(product + "：库内无 " + product + "9999 主连标的，跳过（不瞎挂）");
                continue;
            }
            BigDecimal futuresPrice = mainContinuousClose(instrumentId, date);
            BigDecimal spot = existingSpotPrice(product, date);
            BigDecimal basis = (spot != null && futuresPrice != null) ? spot.subtract(futuresPrice) : null;

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("receiptUnit", "张");
            payload.put("unitNote", receipt.unitNote());
            payload.put("detailRows", receipt.detailRows());
            payload.put("inventoryUnit", null);
            payload.put("basisFormula", "spotPrice - futuresPrice（同品种同交易日）");
            payload.put("futuresSource", futuresPrice == null ? null : "quantpf_market_bar(" + product + "9999)");
            payload.put("spotSource", spot == null ? null : "手工录入");
            payload.put("note", "仓单单位「张」未换算吨数（各品种每张吨数不同，避免系统性误差）；"
                + "现货价无自动来源，未录入时 basis 留空");

            int affected = jdbc.update(
                "INSERT INTO quantpf_futures_supply_demand (pk_id, dataset_code, market_code, instrument_id, "
                    + "natural_key, effective_date, as_of, available_at, source, source_interface, source_version, "
                    + "quality_status, payload, trade_date, contract_code, warehouse_receipt, inventory, "
                    + "spot_price, futures_price, basis) "
                    + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,CAST(? AS JSON),?,?,?,?,?,?,?) "
                    + "ON DUPLICATE KEY UPDATE warehouse_receipt=VALUES(warehouse_receipt), "
                    + "futures_price=VALUES(futures_price), spot_price=VALUES(spot_price), basis=VALUES(basis), "
                    + "payload=VALUES(payload), available_at=VALUES(available_at), update_time=UTC_TIMESTAMP(3)",
                snowflake.nextId(), DATASET_CODE, MARKET_CODE, instrumentId,
                product + "|" + date.format(YMD_DASH), date,
                utcOf(date, 16, 0), utcOf(date, 16, 0),
                SOURCE_CZCE_WH, SOURCE_INTERFACE, SOURCE_VERSION, "READY",
                json.writeValueAsString(payload), date, product + "9999",
                receipt.receipts(), null, spot, futuresPrice, basis);
            if (affected == 1) {
                written++;
            } else {
                updated++;
            }
            details.add(product + "：仓单 " + receipt.receipts().stripTrailingZeros().toPlainString() + " 张"
                + (futuresPrice == null ? "（无期货价）" : "，期货价 " + futuresPrice.toPlainString())
                + (basis == null ? "，基差待现货价" : "，基差 " + basis.toPlainString()));
        }
        log.info("郑商所仓单采集完成 date={} 品种={} 新增={} 更新={} 跳过={}", date, parsed.products().size(), written, updated, skipped);
        return new CollectResult(date.format(YMD_DASH), parsed.products().size(), written, updated, skipped, details);
    }

    // ------------------------------------------------------- 手工录现货价

    /**
     * 录入某品种某日的现货价，并立即重算该行基差。
     *
     * <p>之所以做成手工接口：现货价没有可靠的公开自动源，硬接来路不明的报价
     * 会让整条基差链失去可信度。人给的数，责任清晰。</p>
     *
     * @param product   品种代码（如 SR）
     * @param tradeDate yyyyMMdd 或 yyyy-MM-dd
     * @param spotPrice 现货价（元/吨，必须 > 0）
     */
    @Transactional(rollbackFor = Exception.class)
    public BasisResult setSpotPrice(String product, String tradeDate, BigDecimal spotPrice) {
        if (product == null || product.isBlank()) {
            throw new ServiceException("品种代码不能为空");
        }
        if (spotPrice == null || spotPrice.signum() <= 0) {
            throw new ServiceException("现货价必须大于 0");
        }
        String p = product.trim().toUpperCase(Locale.ROOT);
        LocalDate date = resolveDate(tradeDate);
        String key = p + "|" + date.format(YMD_DASH);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT pk_id, futures_price FROM quantpf_futures_supply_demand "
                + "WHERE dataset_code = ? AND natural_key = ?", DATASET_CODE, key);
        if (rows.isEmpty()) {
            throw new ServiceException("未找到 " + p + " 在 " + date.format(YMD_DASH)
                + " 的供给需求行，请先采集该日仓单再录现货价");
        }
        int computed = 0;
        for (Map<String, Object> row : rows) {
            Object fp = row.get("futures_price");
            BigDecimal futures = fp == null ? null : new BigDecimal(fp.toString());
            BigDecimal basis = futures == null ? null : spotPrice.subtract(futures);
            jdbc.update("UPDATE quantpf_futures_supply_demand SET spot_price = ?, basis = ?, "
                    + "available_at = UTC_TIMESTAMP(3), update_time = UTC_TIMESTAMP(3) WHERE pk_id = ?",
                spotPrice, basis, row.get("pk_id"));
            if (basis != null) {
                computed++;
            }
        }
        return new BasisResult(rows.size(), computed, rows.size() - computed);
    }

    // ------------------------------------------------------------ 查询

    /** 查询供给需求（现货/基差/仓单）列表。 */
    public Map<String, Object> query(String product, String tradeDateStart, String tradeDateEnd,
                                     int pageNum, int pageSize) {
        int safePage = Math.max(pageNum, 1);
        int safeSize = Math.min(Math.max(pageSize, 1), 200);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (product != null && !product.isBlank()) {
            where.append(" AND s.natural_key LIKE ?");
            args.add(product.trim().toUpperCase(Locale.ROOT) + "|%");
        }
        if (tradeDateStart != null && !tradeDateStart.isBlank()) {
            where.append(" AND s.trade_date >= ?");
            args.add(tradeDateStart.trim());
        }
        if (tradeDateEnd != null && !tradeDateEnd.isBlank()) {
            where.append(" AND s.trade_date <= ?");
            args.add(tradeDateEnd.trim());
        }
        Long total = jdbc.queryForObject(
            "SELECT COUNT(*) FROM quantpf_futures_supply_demand s" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((safePage - 1) * safeSize);
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT s.pk_id AS pkId, s.natural_key AS naturalKey, s.trade_date AS tradeDate, "
                + "s.contract_code AS contractCode, i.instrument_code AS instrumentCode, "
                + "s.warehouse_receipt AS warehouseReceipt, s.inventory AS inventory, "
                + "s.spot_price AS spotPrice, s.futures_price AS futuresPrice, s.basis AS basis, "
                + "s.source AS source, s.available_at AS availableAt "
                + "FROM quantpf_futures_supply_demand s "
                + "LEFT JOIN quantpf_instrument i ON i.pk_id = s.instrument_id"
                + where + " ORDER BY s.trade_date DESC, s.natural_key ASC LIMIT ? OFFSET ?",
            pageArgs.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total == null ? 0L : total);
        result.put("basisFormula", "basis = spotPrice - futuresPrice（同品种同交易日；现货价未录入时为空）");
        result.put("receiptUnit", "张");
        return result;
    }

    // ------------------------------------------------------------ 内部

    /**
     * 编码择优解码：UTF-8 与 GBK 各解一遍，取「替换符（U+FFFD）」更少的那个。
     *
     * <p>为什么不一刀切写死：交易所文件编码随年份/站点改版可能变。2026-12-13 实测该文件是
     * UTF-8（按 GBK 解会有 441 个替换符，中文全错位）；写死任何一个都可能在某天静默解析失败。</p>
     */
    static String decodeBest(byte[] bytes) {
        String utf8 = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        long u = utf8.chars().filter(c -> c == 0xFFFD).count();
        if (u == 0L) {
            return utf8;
        }
        String gbk = new String(bytes, Charset.forName("GBK"));
        long g = gbk.chars().filter(c -> c == 0xFFFD).count();
        return g < u ? gbk : utf8;
    }

    /** 主连标的 pk_id（{@code <品种>9999}）。查不到返回 null——不瞎挂到别的标的。 */
    private Long mainContinuousInstrumentId(String product) {
        List<Long> ids = jdbc.queryForList(
            "SELECT pk_id FROM quantpf_instrument WHERE instrument_code = ? AND product_type = 'FUTURE'",
            Long.class, product + "9999");
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** 主连当日收盘价（无当日数据返回 null）。 */
    private BigDecimal mainContinuousClose(Long instrumentId, LocalDate date) {
        List<BigDecimal> v = jdbc.queryForList(
            "SELECT close_price FROM quantpf_market_bar "
                + "WHERE instrument_id = ? AND timeframe = 'DAY' AND DATE(bar_time) = ?",
            BigDecimal.class, instrumentId, date.format(YMD_DASH));
        return v.isEmpty() ? null : v.get(0);
    }

    /** 已录入的现货价（用于重复采集时不丢失人工数据）。 */
    private BigDecimal existingSpotPrice(String product, LocalDate date) {
        List<BigDecimal> v = jdbc.queryForList(
            "SELECT spot_price FROM quantpf_futures_supply_demand WHERE dataset_code = ? AND natural_key = ?",
            BigDecimal.class, DATASET_CODE, product + "|" + date.format(YMD_DASH));
        return v.isEmpty() ? null : v.get(0);
    }

    private static LocalDate resolveDate(String tradeDate) {
        if (tradeDate == null || tradeDate.isBlank()) {
            return LocalDate.now(MARKET_ZONE);
        }
        String v = tradeDate.trim();
        try {
            if (v.length() == 8 && v.chars().allMatch(Character::isDigit)) {
                return LocalDate.parse(v, YMD);
            }
            return LocalDate.parse(v, YMD_DASH);
        } catch (RuntimeException ex) {
            throw new ServiceException("日期格式非法（yyyyMMdd 或 yyyy-MM-dd）：" + tradeDate);
        }
    }

    private static LocalDateTime utcOf(LocalDate date, int hour, int minute) {
        return date.atTime(hour, minute).atZone(MARKET_ZONE)
            .withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    /** 简单限流：复用交易所配置的最小间隔，避免把官网打挂。 */
    private void throttle() {
        long min = Math.max(exchangeProps.getMinIntervalMs(), 1000L);
        long last = exchangeProps.getLastRequestAt();
        long wait = last + min - System.currentTimeMillis();
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ServiceException("限速等待被中断");
            }
        }
        exchangeProps.setLastRequestAt(System.currentTimeMillis());
    }
}
