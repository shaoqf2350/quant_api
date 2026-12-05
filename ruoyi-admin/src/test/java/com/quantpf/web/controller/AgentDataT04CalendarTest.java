package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.quantpf.research.data.calendar.CalendarProperties;
import com.quantpf.research.data.calendar.CalendarSeedImporter;
import com.quantpf.research.data.provider.MarketCalendarProvider;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.tushare.CollectorJob;
import com.quantpf.research.data.tushare.CollectorProperties;
import com.quantpf.research.data.tushare.TushareClient;
import com.quantpf.research.data.tushare.TushareFieldMapper;
import com.quantpf.research.data.tushare.TushareProperties;
import com.quantpf.research.data.tushare.TushareRateLimiter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * DATA-04（R8-S1）日历落库验收：种子导入幂等、列映射、OFF 零写入零联网、
 * 次年不外推、D3 由 NOT_READY 转 READY。
 *
 * <p>种子数据是<b>正式参考数据</b>（交易所公告口径），导入后长期保留，测试不做删除；
 * 这是本组用例与 D1 行情用例“try/finally 真删”的唯一例外，理由写进交付说明。</p>
 */
class AgentDataT04CalendarTest {

    private static final String CAL = "CN_A_SHARE";

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    private static CalendarProperties props(CalendarProperties.SeedImportMode mode) {
        var props = new CalendarProperties();
        props.setSeedImportMode(mode);
        return props;
    }

    private static CalendarSeedImporter importer(JdbcTemplate jdbc, CalendarProperties.SeedImportMode mode) {
        return new CalendarSeedImporter(props(mode), jdbc, new Snowflake(21, 7));
    }

    @Test
    @DisplayName("T04-13 OFF 模式：不读种子、不碰库、不联网；trade-cal 关闭时采集也零请求")
    void offModeTouchesNothing() {
        // 故意给一个不存在的种子路径：只要 OFF 去读文件就会抛错
        var props = new CalendarProperties();
        props.setSeedImportMode(CalendarProperties.SeedImportMode.OFF);
        props.setSeedLocation("db/seed/not-exists-calendar.csv");
        var jdbc = mock(JdbcTemplate.class);
        var result = new CalendarSeedImporter(props, jdbc, new Snowflake(3, 3)).importSeed();
        assertEquals(0, result.dayUpserts());
        assertTrue(result.skipped());
        verifyNoInteractions(jdbc);

        // 采集侧：trade-cal-enabled=false → 走种子（OFF 时 0），且绝不发网络请求
        var client = mock(TushareClient.class);
        var tushareProps = new TushareProperties();
        var job = new CollectorJob(new CollectorProperties(), client, new TushareRateLimiter(),
            new TushareFieldMapper(), null, jdbc, new Snowflake(3, 4), tushareProps,
            new CalendarSeedImporter(props, jdbc, new Snowflake(3, 5)));
        assertEquals(0, job.collectCalendar());
        verify(client, never()).tradeCal(anyString(), anyString(), anyString());
        verify(client, never()).daily(anyString(), anyString(), anyString());
        verifyNoInteractions(jdbc);
        System.out.println("EVIDENCE-R8-3 NETWORK_CALLS=0 TOKEN_REQUIRED=false MODE=OFF");
    }

    @Test
    @DisplayName("T04-11 种子导入幂等：连导两次，行数/开市天数/主键全不变")
    void seedImportIsIdempotent() {
        var jdbc = new JdbcTemplate(ds());
        var first = importer(jdbc, CalendarProperties.SeedImportMode.FORCE).importSeed();
        assertEquals(1, first.defUpserts());
        assertEquals(365, first.dayUpserts(), "2026 全年自然日 365 行");
        assertEquals(2, first.sessionUpserts(), "REGULAR 两个时段");
        assertEquals(LocalDate.of(2026, 12, 31), first.maxDate());

        long days1 = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'");
        long open1 = sumOpen(jdbc);
        long distinct1 = count(jdbc, "SELECT COUNT(DISTINCT d.market_local_date) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'");
        Long pkHead = dayPk(jdbc, "2026-01-01");
        Long pkTail = dayPk(jdbc, "2026-12-31");

        var second = importer(jdbc, CalendarProperties.SeedImportMode.FORCE).importSeed();
        assertEquals(first.dayUpserts(), second.dayUpserts(), "第二次仍主张写 365 行（upsert）");

        long days2 = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'");
        long open2 = sumOpen(jdbc);
        long distinct2 = count(jdbc, "SELECT COUNT(DISTINCT d.market_local_date) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'");
        assertEquals(days1, days2, "重复导入不得新增/删除行");
        assertEquals(open1, open2, "开市天数必须不变");
        assertEquals(distinct1, distinct2);
        assertEquals(pkHead, dayPk(jdbc, "2026-01-01"), "pk_id 抖动（DELETE 重插）");
        assertEquals(pkTail, dayPk(jdbc, "2026-12-31"));
        assertEquals(1, count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_def WHERE calendar_code='" + CAL + "'"),
            "calendar_def 只能有 1 行");
        assertEquals(2, count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_session s "
            + "JOIN quantpf_calendar_def f ON f.pk_id=s.calendar_id WHERE f.calendar_code='" + CAL + "'"));
        System.out.println("EVIDENCE-R8-2 IMPORT_TWICE_SAME=true PKID_STABLE=true DAYS=" + days2
            + " OPEN_DAYS=" + open2 + " DEFS=1 SESSIONS=2");
    }

    @Test
    @DisplayName("T04-12 列映射：market_local_date/previous/next/day_status/quality_status 逐项对齐种子")
    void columnMapping() {
        var jdbc = new JdbcTemplate(ds());
        importer(jdbc, CalendarProperties.SeedImportMode.FORCE).importSeed();

        Map<String, Object> closed = day(jdbc, "2026-01-01");
        assertEquals(0, intOf(closed.get("is_open")), "元旦休市");
        assertEquals("CLOSED", closed.get("day_status"), "day_status 默认 OPEN 会让休市日变开市");
        assertEquals("0", closed.get("is_open_raw"));
        assertNull(closed.get("previous_trade_date"));
        assertEquals("2026-01-05", String.valueOf(closed.get("next_trade_date")));
        assertEquals("AVAILABLE", closed.get("quality_status"), "官方公告导入固定 AVAILABLE");

        Map<String, Object> firstOpen = day(jdbc, "2026-01-05");
        assertEquals(1, intOf(firstOpen.get("is_open")));
        assertEquals("OPEN", firstOpen.get("day_status"));
        assertNull(firstOpen.get("previous_trade_date"), "首段无前值必须 NULL，不得猜日期");
        assertEquals("2026-01-06", String.valueOf(firstOpen.get("next_trade_date")));

        Map<String, Object> secondOpen = day(jdbc, "2026-01-06");
        assertEquals("2026-01-05", String.valueOf(secondOpen.get("previous_trade_date")));

        Map<String, Object> tail = day(jdbc, "2026-12-31");
        assertEquals(1, intOf(tail.get("is_open")));
        assertNull(tail.get("next_trade_date"), "年末最后一个交易日 next 为 NULL");

        long preNull = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL
            + "' AND d.previous_trade_date IS NULL");
        long tailNull = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL
            + "' AND d.is_open=1 AND d.next_trade_date IS NULL");
        long mismatch = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL
            + "' AND ((d.is_open=1 AND d.day_status<>'OPEN') OR (d.is_open=0 AND d.day_status<>'CLOSED'))");
        assertEquals(5, preNull, "种子首段 01-01..01-05 无前值 → 5 个 NULL");
        assertEquals(1, tailNull, "仅 2026-12-31 的 next 为 NULL");
        assertEquals(0, mismatch, "is_open 与 day_status 必须同源一致");
        System.out.println("EVIDENCE-R8-4 PRETRADE_NULL=" + preNull + " NEXT_TRADE_TAIL_NULL=" + tailNull
            + " DAY_STATUS_MISMATCH=" + mismatch);
    }

    @Test
    @DisplayName("T04-14 2027 不外推：库内无 2027 行，日志标记 CALENDAR_YEAR_NOT_PUBLISHED")
    void noExtrapolationToNextYear() {
        var jdbc = new JdbcTemplate(ds());
        var result = importer(jdbc, CalendarProperties.SeedImportMode.FORCE).importSeed();
        assertEquals(2027, result.unpublishedYear(), "次年（2027）安排未公布，只记录不外推");
        assertEquals(LocalDate.of(2026, 12, 31), result.maxDate());
        long nextYearRows = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL
            + "' AND d.market_local_date>='2027-01-01'");
        assertEquals(0, nextYearRows, "不得按“每年 242 天”外推 2027");
        System.out.println("EVIDENCE-T04-14 NO_EXTRAPOLATION=true UNPUBLISHED_YEAR=" + result.unpublishedYear()
            + " ROWS_2027=" + nextYearRows);
    }

    @Test
    @DisplayName("R8-1 D3 由 NOT_READY 转 READY：探针 READY、days/sessions 来自真实表")
    void d3BecomesReady() {
        var jdbc = new JdbcTemplate(ds());
        importer(jdbc, CalendarProperties.SeedImportMode.FORCE).importSeed();

        var provider = new MarketCalendarProvider(jdbc);
        var probe = provider.probe(new ProbeContext("market.calendar", "a_share", null));
        assertEquals("READY", probe.status(), "有 ACTIVE 的 CN_A_SHARE 定义后 D3 必须 READY");
        assertNull(probe.missingReason());

        ProviderSlice slice = provider.load(new AgentDataRequest("market.calendar", "a_share", null,
            "2026-12-05T00:00:00Z", "2026-12-02", null, "2026-12-01", "2026-12-03", null));
        assertEquals("READY", slice.dataStatus());
        Map<?, ?> data = (Map<?, ?>) slice.data();
        List<?> days = (List<?>) data.get("days");
        List<?> sessions = (List<?>) data.get("sessions");
        assertEquals(3, days.size(), "2026-12-01..12-03 三天");
        assertEquals(2, sessions.size(), "REGULAR 两个时段");

        long defs = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_def WHERE calendar_code='" + CAL + "'");
        long calDays = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'");
        long openDays = sumOpen(jdbc);
        long sessionRows = count(jdbc, "SELECT COUNT(*) FROM quantpf_calendar_session s "
            + "JOIN quantpf_calendar_def f ON f.pk_id=s.calendar_id WHERE f.calendar_code='" + CAL + "'");
        assertEquals(1, defs);
        assertEquals(365, calDays);
        assertEquals(242, openDays);
        assertEquals(2, sessionRows);
        assertFalse(days.isEmpty());
        assertNotNull(data.get("timezone"));
        System.out.println("EVIDENCE-R8-1 CAL_DEF=" + defs + " CAL_DAYS=" + calDays + " OPEN_DAYS=" + openDays
            + " SESSIONS=" + sessionRows + " D3=" + probe.status());
    }

    private static Map<String, Object> day(JdbcTemplate jdbc, String date) {
        return jdbc.queryForMap("""
            SELECT d.is_open,d.is_open_raw,d.day_status,d.previous_trade_date,d.next_trade_date,d.quality_status
            FROM quantpf_calendar_day d JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
            WHERE f.calendar_code=? AND d.market_local_date=?
            """, CAL, date);
    }

    private static Long dayPk(JdbcTemplate jdbc, String date) {
        return jdbc.queryForObject("""
            SELECT d.pk_id FROM quantpf_calendar_day d JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
            WHERE f.calendar_code=? AND d.market_local_date=?
            """, Long.class, CAL, date);
    }

    private static long sumOpen(JdbcTemplate jdbc) {
        Long sum = jdbc.queryForObject("SELECT SUM(d.is_open) FROM quantpf_calendar_day d "
            + "JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id WHERE f.calendar_code='" + CAL + "'",
            Long.class);
        return sum == null ? 0 : sum;
    }

    private static long count(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }

    /** MySQL {@code TINYINT(1)} 默认按 Boolean 返回，必须兼容两种形态。 */
    private static int intOf(Object value) {
        if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        return ((Number) value).intValue();
    }
}
