package com.quantpf.research.data.tushare;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.research.data.calendar.CalendarSeedImporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Tushare 采集任务（默认关闭）。写入走实体 + Mapper，instrument 只解析不创建。
 *
 * <p>两类采集：{@code daily} → {@code quantpf_market_bar}；交易日历 → 种子 CSV 或
 * {@code trade_cal}（后者需积分，默认关闭）。采集器关闭时两者都不写库。</p>
 */
@Component
public class CollectorJob {

    private static final Logger LOG = LoggerFactory.getLogger(CollectorJob.class);
    private static final DateTimeFormatter COMPACT_DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final CollectorProperties properties;
    private final TushareClient client;
    private final TushareRateLimiter limiter;
    private final TushareFieldMapper mapper;
    private final MarketBarMapper barMapper;
    private final JdbcTemplate jdbc;
    private final Snowflake ids;
    private final TushareProperties tushareProperties;
    private final CalendarSeedImporter calendarImporter;

    @Autowired
    public CollectorJob(CollectorProperties properties, TushareClient client, TushareRateLimiter limiter,
                        TushareFieldMapper mapper, MarketBarMapper barMapper, JdbcTemplate jdbc, Snowflake ids,
                        TushareProperties tushareProperties, CalendarSeedImporter calendarImporter) {
        this.properties = properties;
        this.client = client;
        this.limiter = limiter;
        this.mapper = mapper;
        this.barMapper = barMapper;
        this.jdbc = jdbc;
        this.ids = ids;
        this.tushareProperties = tushareProperties;
        this.calendarImporter = calendarImporter;
    }

    /** 兼容仅验解析/关闭态的单测；日历与 trade_cal 分支在这些场景用不到。 */
    public CollectorJob(CollectorProperties properties, TushareClient client, TushareRateLimiter limiter,
                        TushareFieldMapper mapper, MarketBarMapper barMapper, JdbcTemplate jdbc, Snowflake ids) {
        this(properties, client, limiter, mapper, barMapper, jdbc, ids, null, null);
    }

    /** 每日 18:30 采集（默认关闭时为空转）。 */
    @Scheduled(cron = "0 30 18 * * *", zone = "Asia/Shanghai")
    public void scheduled() {
        if (!properties.isEnabled()) {
            return;
        }
        run();
        collectIndexDaily();
        collectCalendar();
    }

    /**
     * 采集近 backfill-days 天的个股日线（幂等）。
     *
     * <p>DATA-05：先用 {@code stock_basic} 取一份上游股票列表做“存在性”校验（只读，不写
     * {@code quantpf_instrument}）；上游列表拿不到（无权限/网络失败）时只 WARN，仍按配置清单采集，
     * 不阻断、不 500。</p>
     *
     * @return 本次写入/更新行数
     */
    public int run() {
        if (!properties.isEnabled()) {
            return 0;
        }
        if (!client.available()) {
            LOG.warn("采集器已开启但 TUSHARE_TOKEN 缺失，跳过");
            return 0;
        }
        List<String> targets = properties.getInstruments();
        if (targets.isEmpty()) {
            return 0;
        }
        Set<String> universe = fetchStockUniverse();
        int written = 0;
        for (String tsCode : targets) {
            if (!universe.isEmpty() && !universe.contains(tsCode)) {
                LOG.warn("上游 stock_basic 未列出该标的，跳过采集：{}", tsCode);
                continue;
            }
            Long instrumentId = resolveInstrument(tsCode, "STOCK");
            if (instrumentId == null) {
                LOG.warn("本地无该标的（asset_class=STOCK），跳过采集：{}", tsCode);
                continue;
            }
            written += collectBars("daily", instrumentId, () -> callDaily(tsCode));
        }
        return written;
    }

    /**
     * 幂等回灌入口（DATA-12）：按标的与日期区间补采个股日线。
     *
     * <p>可断点续跑：同一区间重复调用不产生重复行（唯一键命中走更新，且更新分支保留
     * {@code created_at}），中断后按更小的时间片重入即可。</p>
     *
     * @param tsCodes 标的清单（形如 600000.SH）
     * @param startDate 起日 yyyyMMdd
     * @param endDate 止日 yyyyMMdd
     * @return 本次写入/更新行数
     */
    public int backfill(List<String> tsCodes, String startDate, String endDate) {
        if (!properties.isEnabled() || tsCodes == null || tsCodes.isEmpty()
            || startDate == null || endDate == null) {
            return 0;
        }
        if (!client.available()) {
            LOG.warn("回灌需要 TUSHARE_TOKEN，已跳过");
            return 0;
        }
        int written = 0;
        for (String tsCode : tsCodes) {
            Long instrumentId = resolveInstrument(tsCode, "STOCK");
            if (instrumentId == null) {
                LOG.warn("回灌跳过：本地无该标的（asset_class=STOCK）{}", tsCode);
                continue;
            }
            written += collectBars("daily", instrumentId, () -> client.daily(tsCode, startDate, endDate));
        }
        return written;
    }

    /** 日线收盘落库时刻（daily_basic 对应的“当日 15:00”口径）。 */
    public static final java.time.LocalTime DAILY_BAR_CLOSE = java.time.LocalTime.of(15, 0);

    /**
     * 换手率回填入口（IMPL-2.31）：按交易日拉 {@code daily_basic(trade_date)}，只覆盖本地已有日线行。
     *
     * <p>约束：</p>
     * <ul>
     *   <li>受 {@link TushareRateLimiter} 的 {@code daily_basic=3600s} 约束；同一小时重复调用在此
     *       本地短路，不发请求（该接口失败也计数，重试只会越锁越死）；</li>
     *   <li>只更新 {@code asset_class='STOCK'} 且当日 15:00 的已有行；现存数据由
     *       {@code TushareFieldMapper} 按 {@code atStartOfDay()} 落库，主口径未命中时退化为同日
     *       00:00 行（口径兼容，不是吞错）；</li>
     *   <li>覆盖成功即置该行 {@code pit_version=NULL}，并把该标的的 SYNTH DQ 记录置
     *       {@code issue_status='CLOSED'}、{@code quality_status='AVAILABLE'}。</li>
     * </ul>
     *
     * @param tradeDate 交易日
     * @return 实际覆盖行数（短路 / 无 token 时为 0）
     */
    public int backfillTurnover(LocalDate tradeDate) {
        if (tradeDate == null) {
            return 0;
        }
        if (!client.available()) {
            LOG.warn("换手率回填需要 TUSHARE_TOKEN，已跳过");
            return 0;
        }
        if (limiter.tryAcquire("daily_basic").isEmpty()) {
            LOG.warn("daily_basic 同一小时已调用过，本地短路（不发请求、不换 40203）");
            return 0;
        }
        String date = tradeDate.format(COMPACT_DATE);
        JsonNode resp;
        try {
            resp = client.dailyBasic(date);
        } catch (com.quantpf.research.data.spi.DatasetNotReadyException ex) {
            // 客户端在 code!=0 时已原样 WARN 过 msg（如 40203 频率超限），这里再记录一次调用口径后返回 0
            LOG.warn("daily_basic 调用被拒，按 0 行返回：api=daily_basic msg={}", ex.getMessage());
            return 0;
        }
        int bizCode = resp.path("code").asInt(0);
        if (bizCode != 0) {
            LOG.warn("daily_basic 返回业务码 {}：msg={}", bizCode, resp.path("msg").asString(""));
            return 0;
        }
        JsonNode data = resp.path("data");
        JsonNode fields = data.path("fields");
        int tsIdx = -1;
        int trIdx = -1;
        for (int i = 0; i < fields.size(); i++) {
            String name = fields.get(i).asString();
            if ("ts_code".equals(name)) {
                tsIdx = i;
            }
            if ("turnover_rate".equals(name)) {
                trIdx = i;
            }
        }
        if (tsIdx < 0 || trIdx < 0) {
            LOG.warn("daily_basic 返回缺 ts_code/turnover_rate 字段，跳过：{}", date);
            return 0;
        }
        Map<String, Long> stocks = stockIdsByTsCode();
        int updated = 0;
        int closedIssues = 0;
        for (JsonNode item : data.path("items")) {
            JsonNode turnoverRate = item.path(trIdx);
            if (turnoverRate.isNull()) {
                continue;
            }
            String tsCode = item.path(tsIdx).asString("");
            Long instrumentId = stocks.get(tsCode);
            if (instrumentId == null) {
                continue;
            }
            int n = jdbc.update(
                "UPDATE quantpf_market_bar SET turnover_rate=?, pit_version=NULL "
                    + "WHERE instrument_id=? AND bar_time=?",
                turnoverRate.numberValue(), instrumentId, tradeDate.atTime(DAILY_BAR_CLOSE));
            if (n == 0) {
                n = jdbc.update(
                    "UPDATE quantpf_market_bar SET turnover_rate=?, pit_version=NULL "
                        + "WHERE instrument_id=? AND DATE(bar_time)=? AND HOUR(bar_time)=0",
                    turnoverRate.numberValue(), instrumentId, tradeDate.toString());
            }
            if (n == 0) {
                continue;
            }
            updated += n;
            closedIssues += closeSynthIssues(tsCode, instrumentId);
        }
        LOG.info("换手率回填完成：date={} updated={} closedIssues={}", date, updated, closedIssues);
        return updated;
    }

    /** 本地 STOCK 标的：ts_code → instrument_id（一次取，避免逐行查库）。 */
    private Map<String, Long> stockIdsByTsCode() {
        Map<String, Long> result = new HashMap<>();
        jdbc.query("SELECT pk_id,instrument_code,exchange_code FROM quantpf_instrument WHERE asset_class='STOCK'",
            rs -> {
                String suffix = switch (String.valueOf(rs.getString(3))) {
                    case "SSE" -> "SH";
                    case "SZSE" -> "SZ";
                    case "BSE" -> "BJ";
                    default -> null;
                };
                if (suffix != null) {
                    result.put(rs.getString(2) + "." + suffix, rs.getLong(1));
                }
            });
        return result;
    }

    /**
     * 覆盖成功后关闭该标的的 SYNTH 换手率 DQ 记录。
     *
     * <p>R21：1 条 DQ 可能覆盖多个交易日，只有该标的已无 SYNTH 残留才允许关闭；
     * 否则补 1 天就把整条记录置 CLOSED，剩余天仍是合成值却已"合格"。</p>
     */
    private int closeSynthIssues(String tsCode, Long instrumentId) {
        String code = tsCode.contains(".") ? tsCode.substring(0, tsCode.indexOf('.')) : tsCode;
        return jdbc.update("""
            UPDATE quantpf_data_quality_issue
               SET issue_status='CLOSED', quality_status='AVAILABLE',
                   action_taken='daily_basic 真值覆盖，pit_version 已置 NULL；已无 SYNTH 残留',
                   update_time=CURRENT_TIMESTAMP
             WHERE issue_code LIKE ? AND issue_status<>'CLOSED'
               AND NOT EXISTS (SELECT 1 FROM quantpf_market_bar b
                                WHERE b.instrument_id=? AND b.pit_version LIKE 'SYNTH-%')
            """, "DQ-SYNTH-TR-" + code + "-%", instrumentId);
    }

    /**
     * 采集指数日线（DATA-05 第一批）：只认 {@code asset_class='INDEX'} 的标的。
     *
     * <p>000001.SH 是上证指数、000001.SZ 是平安银行——同码不同所不同资产类，
     * 必须由 asset_class + exchange 双重限定，否则指数行情会被写进个股。</p>
     *
     * @return 本次写入/更新行数
     */
    public int collectIndexDaily() {
        if (!properties.isEnabled()) {
            return 0;
        }
        if (!client.available()) {
            LOG.warn("采集器已开启但 TUSHARE_TOKEN 缺失，跳过指数采集");
            return 0;
        }
        List<String> targets = properties.getIndexInstruments();
        if (targets.isEmpty()) {
            return 0;
        }
        int written = 0;
        for (String tsCode : targets) {
            Long instrumentId = resolveInstrument(tsCode, "INDEX");
            if (instrumentId == null) {
                LOG.warn("本地无该指数标的（asset_class=INDEX），跳过采集：{}", tsCode);
                continue;
            }
            written += collectBars("index_daily", instrumentId, () -> callIndexDaily(tsCode));
        }
        return written;
    }

    /**
     * 上游股票列表（只读）。任何失败都返回空集合并 WARN，调用方据此退化为“不过滤”。
     *
     * @return ts_code 集合（形如 000001.SZ）；空集合表示上游列表不可用
     */
    public Set<String> fetchStockUniverse() {
        if (!client.available()) {
            return Set.of();
        }
        JsonNode response;
        try {
            response = client.stockBasic("L");
        } catch (RuntimeException ex) {
            LOG.warn("stock_basic 调用失败（不阻断，按配置清单继续）：{}", ex.getMessage());
            return Set.of();
        }
        if (response == null || response.path("code").asInt(0) != 0) {
            LOG.warn("stock_basic 返回不可用（不阻断，按配置清单继续）");
            return Set.of();
        }
        JsonNode data = response.path("data");
        JsonNode items = data.path("items");
        JsonNode fields = data.path("fields");
        if (items == null || !items.isArray() || !fields.isArray()) {
            return Set.of();
        }
        int codeIndex = -1;
        for (int i = 0; i < fields.size(); i++) {
            if ("ts_code".equals(fields.get(i).asString())) {
                codeIndex = i;
            }
        }
        if (codeIndex < 0) {
            LOG.warn("stock_basic 返回缺 ts_code 字段，按配置清单继续");
            return Set.of();
        }
        Set<String> universe = new java.util.LinkedHashSet<>();
        for (JsonNode row : items) {
            JsonNode code = row.get(codeIndex);
            if (code != null && !code.isNull()) {
                universe.add(code.asString());
            }
        }
        LOG.info("stock_basic 上游标的数={}", universe.size());
        return universe;
    }

    private JsonNode callDaily(String tsCode) {
        return client.daily(tsCode, startDate(), endDate());
    }

    private JsonNode callIndexDaily(String tsCode) {
        return client.indexDaily(tsCode, startDate(), endDate());
    }

    /**
     * 起日按“最近 N 个交易日”取（§5.6.4 ①）：与探针共用
     * {@link com.quantpf.research.data.calendar.TradingDayWindow}，禁止两处各写一套。
     */
    private String startDate() {
        int n = Math.max(1, properties.getBackfillDays());
        return com.quantpf.research.data.calendar.TradingDayWindow.of(jdbc, n, LocalDate.now()).from()
            .toString().replace("-", "");
    }

    private String endDate() {
        return LocalDate.now().toString().replace("-", "");
    }

    private int collectBars(String api, long instrumentId, java.util.function.Supplier<JsonNode> fetch) {
        try {
            long wait = limiter.acquire(api);
            if (wait > 0) {
                LOG.info("Tushare {} 限流等待 {}s", api, wait);
            }
            JsonNode response = fetch.get();
            int code = response.path("code").asInt(0);
            if (code != 0) {
                LOG.warn("Tushare 业务码非 0，跳过：api={} code={} msg={}", api, code,
                    response.path("msg").asString(""));
                return 0;
            }
            JsonNode data = response.path("data");
            JsonNode items = data.path("items");
            JsonNode fields = data.path("fields");
            if (items == null || !items.isArray()) {
                return 0;
            }
            int n = 0;
            LocalDateTime fetchedAt = LocalDateTime.now(ZoneOffset.UTC);
            for (JsonNode row : items) {
                MarketBar bar = mapper.toMarketBar(fields, row, instrumentId, fetchedAt);
                // §5.6.3 ①：available_at 是“数据可见时刻”，日线即当日 bar_time；
                // 采集时刻只属于 created_at（TypeHandler 写 UTC 审计时间），二者禁止互替。
                if (bar.getBarTime() != null) {
                    bar.setAvailableAt(bar.getBarTime());
                }
                MarketBar existing = barMapper.selectOne(new QueryWrapper<MarketBar>()
                    .eq("instrument_id", bar.getInstrumentId())
                    .eq("timeframe", bar.getTimeframe())
                    .eq("bar_time", bar.getBarTime()));
                if (existing == null) {
                    bar.setId(ids.nextId());
                    barMapper.insert(bar);
                } else {
                    bar.setId(existing.getId());
                    // created_at 是首次落库时刻，幂等更新不得覆盖：置空后由 MyBatis-Plus 的
                    // NOT_NULL 更新策略跳过该列（显式 UpdateWrapper 之外的第二种写法，二者等价）
                    bar.setCreatedAt(null);
                    barMapper.updateById(bar);
                }
                n++;
            }
            return n;
        } catch (RuntimeException ex) {
            LOG.warn("采集失败（不阻断）：api={} {}", api, ex.getMessage());
            return 0;
        }
    }

    /**
     * 采集交易日历（R8-S1/C1）。
     *
     * <p>{@code trade-cal-enabled=false}（默认）：零网络，直接走交易所公告种子；
     * {@code true}：调 {@code trade_cal} 与库内日历比对，差异必须为 0。日历采集本身
     * 只要种子路径即可工作，不依赖 token。</p>
     *
     * @return 种子导入的天数，或 trade_cal 与库的差异条数
     */
    public int collectCalendar() {
        if (tushareProperties != null && tushareProperties.isTradeCalEnabled()) {
            return verifyTradeCalAgainstDb();
        }
        return calendarImporter == null ? 0 : calendarImporter.importSeed().dayUpserts();
    }

    /**
     * 会员后用 {@code trade_cal} 复核种子：逐日比对 {@code is_open}，任何差异只告警不阻断。
     *
     * @return 差异条数（含接口未返回而库内有的日期）
     */
    int verifyTradeCalAgainstDb() {
        if (!client.available()) {
            LOG.warn("trade-cal-enabled=true 但 TUSHARE_TOKEN 缺失，跳过 trade_cal 校验");
            return 0;
        }
        String start = "20260101";
        String end = "20261231";
        JsonNode response;
        try {
            response = client.tradeCal("SSE", start, end);
        } catch (RuntimeException ex) {
            LOG.warn("trade_cal 调用失败（不阻断）：{}", ex.getMessage());
            return 0;
        }
        if (response.path("code").asInt(0) != 0) {
            LOG.warn("trade_cal 业务码非 0，跳过校验：code={}", response.path("code").asInt(0));
            return 0;
        }
        JsonNode data = response.path("data");
        JsonNode items = data.path("items");
        JsonNode fields = data.path("fields");
        if (items == null || !items.isArray() || !fields.isArray()) {
            return 0;
        }
        int dateIndex = -1;
        int openIndex = -1;
        for (int i = 0; i < fields.size(); i++) {
            String name = fields.get(i).asString();
            if ("cal_date".equals(name)) {
                dateIndex = i;
            } else if ("is_open".equals(name)) {
                openIndex = i;
            }
        }
        if (dateIndex < 0 || openIndex < 0) {
            LOG.warn("trade_cal 返回缺 cal_date/is_open 字段，跳过校验");
            return 0;
        }
        Map<LocalDate, Integer> local = new HashMap<>();
        if (jdbc != null) {
            jdbc.query("""
                SELECT d.market_local_date,d.is_open FROM quantpf_calendar_day d
                JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
                WHERE f.calendar_code='CN_A_SHARE' AND d.market_local_date BETWEEN ? AND ?
                """, rs -> {
                local.put(rs.getDate(1).toLocalDate(), rs.getInt(2));
            }, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31));
        }
        int diff = 0;
        for (JsonNode row : items) {
            JsonNode dateNode = row.get(dateIndex);
            JsonNode openNode = row.get(openIndex);
            if (dateNode == null || openNode == null) {
                continue;
            }
            LocalDate date = LocalDate.parse(dateNode.asString(), COMPACT_DATE);
            int open = "1".equals(openNode.asString()) ? 1 : 0;
            Integer existing = local.remove(date);
            if (existing == null || existing != open) {
                diff++;
            }
        }
        diff += local.size();
        if (diff > 0) {
            LOG.warn("CALENDAR_SOURCE_MISMATCH interface=trade_cal diff={}（种子与交易所口径不一致，需人工复核）", diff);
        } else {
            LOG.info("CALENDAR_SOURCE_MATCH interface=trade_cal diff=0");
        }
        return diff;
    }

    /**
     * tsCode → 本地 instrument pk_id（只解析，不创建）。
     *
     * @param tsCode 形如 000001.SZ
     * @return pk_id 或 null
     */
    Long resolveInstrument(String tsCode) {
        return resolveInstrument(tsCode, "STOCK");
    }

    /**
     * tsCode → 指定资产类的本地 instrument pk_id（只解析，不创建）。
     *
     * <p>R7-1 不变：按 instrument_code + status='ACTIVE' 查，并强制 asset_class 与交易所；
     * 查不到返回 {@code null}，调用方 WARN 跳过——<b>禁止自建 instrument</b>（归 DATA-06）。</p>
     *
     * <p>DATA-05：000001.SH（上证指数）与 000001.SZ（平安银行）同码不同所不同资产类，
     * 只按 code 查会串号，故 {@code assetClass} 必须参与匹配。</p>
     *
     * @param tsCode     形如 000001.SZ / 000300.SH
     * @param assetClass STOCK / INDEX
     * @return pk_id 或 null
     */
    Long resolveInstrument(String tsCode, String assetClass) {
        if (tsCode == null || tsCode.isBlank()) {
            return null;
        }
        String code = tsCode.contains(".") ? tsCode.substring(0, tsCode.indexOf('.')) : tsCode;
        String exchange = exchangeOf(tsCode);
        List<Long> ids = jdbc.query("""
            SELECT pk_id FROM quantpf_instrument
            WHERE instrument_code=? AND status='ACTIVE' AND asset_class=?
              AND (? IS NULL OR exchange_code=?)
            LIMIT 1
            """, (rs, n) -> rs.getLong(1), code, assetClass, exchange, exchange);
        return ids.isEmpty() ? null : ids.getFirst();
    }

    /**
     * tsCode 后缀 → 本地交易所码。000001.SH 与 000001.SZ 是两只不同标的（上证指数 / 平安银行），
     * 不带交易所过滤会把指数行情写到同码个股上。
     *
     * @param tsCode 形如 000001.SH
     * @return SSE/SZSE/BSE，无法识别时为 null（此时只按代码匹配）
     */
    static String exchangeOf(String tsCode) {
        int dot = tsCode.indexOf('.');
        if (dot < 0) {
            return null;
        }
        return switch (tsCode.substring(dot + 1).trim().toUpperCase(java.util.Locale.ROOT)) {
            case "SH" -> "SSE";
            case "SZ" -> "SZSE";
            case "BJ" -> "BSE";
            default -> null;
        };
    }
}
