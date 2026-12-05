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
        collectCalendar();
    }

    /**
     * 采集近 backfill-days 天的日线（幂等）。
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
        int written = 0;
        for (String tsCode : properties.getInstruments()) {
            Long instrumentId = resolveInstrument(tsCode);
            if (instrumentId == null) {
                LOG.warn("本地无该标的，跳过采集：{}", tsCode);
                continue;
            }
            written += collectOne(tsCode, instrumentId);
        }
        return written;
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

    private int collectOne(String tsCode, long instrumentId) {
        try {
            long wait = limiter.acquire("daily");
            if (wait > 0) {
                LOG.info("Tushare daily 限流等待 {}s", wait);
            }
            String end = LocalDate.now().toString().replace("-", "");
            String start = LocalDate.now().minusDays(properties.getBackfillDays()).toString()
                .replace("-", "");
            JsonNode response = client.daily(tsCode, start, end);
            int code = response.path("code").asInt(0);
            if (code != 0) {
                LOG.warn("Tushare 业务码非 0，跳过：code={}，msg={}", code, response.path("msg").asString(""));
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
            LOG.warn("采集失败（不阻断）：{}", ex.getMessage());
            return 0;
        }
    }

    /**
     * tsCode → 本地 instrument pk_id（只解析，不创建）。
     *
     * @param tsCode 形如 000001.SZ
     * @return pk_id 或 null
     */
    Long resolveInstrument(String tsCode) {
        if (tsCode == null || tsCode.isBlank()) {
            return null;
        }
        String code = tsCode.contains(".") ? tsCode.substring(0, tsCode.indexOf('.')) : tsCode;
        String exchange = exchangeOf(tsCode);
        List<Long> ids = jdbc.query("""
            SELECT pk_id FROM quantpf_instrument
            WHERE instrument_code=? AND status='ACTIVE' AND asset_class='STOCK'
              AND (? IS NULL OR exchange_code=?)
            LIMIT 1
            """, (rs, n) -> rs.getLong(1), code, exchange, exchange);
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
