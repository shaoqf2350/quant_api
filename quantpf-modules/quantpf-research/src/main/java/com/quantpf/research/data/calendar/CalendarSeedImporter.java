package com.quantpf.research.data.calendar;

import cn.hutool.core.lang.Snowflake;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 交易日历种子导入（D3 / R8-S1，口径见详设_6 附录 §5.6.1）。
 *
 * <p>数据源是深交所 {@code monthList} 抓取的全年种子 CSV（免 token、免积分），
 * 列序固定 {@code cal_date,is_open,pretrade_date}，无表头，{@code #} 开头为注释。
 * 写入 {@code quantpf_calendar_def / calendar_day / calendar_session} 三张活表，
 * <b>严禁写死表 {@code quantpf_trading_calendar}</b>。</p>
 *
 * <p>幂等口径：一律按唯一键 upsert，禁止 DELETE 后重插（会让 pk_id 抖动、并连带
 * {@code instrument_calendar_binding} 失效）；同一份种子重复导入后行数、开市天数、
 * 主键必须完全不变。</p>
 */
@Component
public class CalendarSeedImporter {

    private static final Logger LOG = LoggerFactory.getLogger(CalendarSeedImporter.class);

    private static final String INSERT_DEF = """
        INSERT INTO quantpf_calendar_def(pk_id,calendar_code,calendar_name,market_type,timezone,
            calendar_level,source_policy,status,version)
        VALUES (?,?,?,?,'Asia/Shanghai','MARKET',?,'ACTIVE','1.0')
        ON DUPLICATE KEY UPDATE market_type=VALUES(market_type),source_policy=VALUES(source_policy),status='ACTIVE'
        """;

    private static final String SELECT_DEF_ID =
        "SELECT pk_id FROM quantpf_calendar_def WHERE calendar_code=?";

    private static final String COUNT_DAYS_IN_RANGE = """
        SELECT COUNT(*) FROM quantpf_calendar_day d
        JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
        WHERE f.calendar_code=? AND d.market_local_date BETWEEN ? AND ?
        """;

    private static final String PREVIOUS_OPEN_BEFORE = """
        SELECT MAX(d.market_local_date) FROM quantpf_calendar_day d
        JOIN quantpf_calendar_def f ON f.pk_id=d.calendar_id
        WHERE f.calendar_code=? AND d.is_open=1 AND d.market_local_date<?
        """;

    private static final String UPSERT_DAY = """
        INSERT INTO quantpf_calendar_day(pk_id,calendar_id,market_local_date,is_open,is_open_raw,day_status,
            previous_trade_date,next_trade_date,quality_status,current_flag)
        VALUES (?,?,?,?,?,?,?,?,'AVAILABLE',1)
        ON DUPLICATE KEY UPDATE is_open=VALUES(is_open),is_open_raw=VALUES(is_open_raw),
            day_status=VALUES(day_status),previous_trade_date=VALUES(previous_trade_date),
            next_trade_date=VALUES(next_trade_date),quality_status='AVAILABLE',current_flag=1
        """;

    private static final String UPSERT_SESSION = """
        INSERT INTO quantpf_calendar_session(pk_id,calendar_id,session_type,market_timezone,sequence_no,
            start_local_time,end_local_time,crosses_midnight,is_tradable,version)
        VALUES (?,?,'REGULAR','Asia/Shanghai',?,?,?,0,1,'1.0')
        ON DUPLICATE KEY UPDATE market_timezone='Asia/Shanghai',start_local_time=VALUES(start_local_time),
            end_local_time=VALUES(end_local_time),is_tradable=1
        """;

    /** A 股连续竞价时段（与 §5.6.1 ③ 的 2 行会话一致）。 */
    private static final LocalTime[] SESSION_STARTS = {LocalTime.of(9, 30), LocalTime.of(13, 0)};
    private static final LocalTime[] SESSION_ENDS = {LocalTime.of(11, 30), LocalTime.of(15, 0)};

    private final CalendarProperties properties;
    private final JdbcTemplate jdbc;
    private final Snowflake ids;

    public CalendarSeedImporter(CalendarProperties properties, JdbcTemplate jdbc, Snowflake ids) {
        this.properties = properties;
        this.jdbc = jdbc;
        this.ids = ids;
    }

    /**
     * 按 {@code seed-import-mode} 导入种子。
     *
     * <p>{@code OFF} 不读文件、不碰库、不联网；{@code INIT} 仅在库内该年区间无数据时导入；
     * {@code FORCE} 以种子重算（仍是 upsert）。</p>
     *
     * @return 导入结果（OFF / INIT 跳过时各项为 0）
     */
    public ImportResult importSeed() {
        if (properties.getSeedImportMode() == CalendarProperties.SeedImportMode.OFF) {
            return ImportResult.off();
        }
        List<SeedRow> rows = readSeed();
        if (rows.isEmpty()) {
            LOG.warn("日历种子为空，跳过导入：{}", properties.getSeedLocation());
            return ImportResult.off();
        }
        LocalDate from = rows.getFirst().date();
        LocalDate to = rows.getLast().date();
        String calendarCode = properties.getCalendarCode();
        if (properties.getSeedImportMode() == CalendarProperties.SeedImportMode.INIT && hasData(from, to)) {
            LOG.info("CALENDAR_SEED_SKIPPED calendar={} reason=EXISTING_DATA from={} to={}", calendarCode, from, to);
            return new ImportResult(0, 0, 0, to, -1, true);
        }

        long calendarId = upsertDefinition(calendarCode);
        LocalDate priorOpen = previousOpenBefore(calendarCode, from);
        fillTradeDates(rows, priorOpen);
        batchUpsertDays(calendarId, rows);
        upsertSessions(calendarId);

        int nextYear = to.getYear() + 1;
        // 次年安排未公布：只记录，不按“每年 242 天”外推（法定节假日逐年由国务院公告，外推必错）
        LOG.warn("CALENDAR_YEAR_NOT_PUBLISHED calendar={} year={} reason=交易所次年安排未公布，禁止外推",
            calendarCode, nextYear);
        LOG.info("CALENDAR_SEED_IMPORTED calendar={} days={} openDays={} sessions=2 from={} to={}",
            calendarCode, rows.size(), rows.stream().filter(SeedRow::open).count(), from, to);
        return new ImportResult(1, rows.size(), SESSION_STARTS.length, to, nextYear, false);
    }

    /**
     * 读取种子 CSV（UTF-8；跳过 {@code #} 注释与空行；无表头）。
     *
     * @return 按日期升序的自然日行
     */
    List<SeedRow> readSeed() {
        Path seed = resolveSeed();
        List<String> lines;
        try {
            lines = Files.readAllLines(seed, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException("读取日历种子失败：" + seed, ex);
        }
        List<SeedRow> rows = new ArrayList<>(lines.size());
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split(",", -1);
            if (parts.length < 2 || parts[0].isBlank()) {
                LOG.warn("日历种子行非法，跳过：{}", line);
                continue;
            }
            LocalDate date = LocalDate.parse(parts[0].trim());
            boolean open = "1".equals(parts[1].trim());
            String previous = parts.length > 2 ? parts[2].trim() : "";
            rows.add(new SeedRow(date, open, previous.isEmpty() ? null : LocalDate.parse(previous)));
        }
        return rows;
    }

    private Path resolveSeed() {
        String location = properties.getSeedLocation();
        Path direct = Path.of(location);
        if (Files.isRegularFile(direct)) {
            return direct;
        }
        // 相对路径按「当前工作目录 → 各级父目录」解析：surefire 的 cwd 是模块目录，运行期是项目根
        Path cursor = Path.of(System.getProperty("user.dir", ".")).toAbsolutePath();
        for (int depth = 0; depth < 5 && cursor != null; depth++) {
            Path candidate = cursor.resolve(location);
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            cursor = cursor.getParent();
        }
        throw new IllegalStateException("日历种子文件不存在：" + location);
    }

    private boolean hasData(LocalDate from, LocalDate to) {
        Integer count = jdbc.queryForObject(COUNT_DAYS_IN_RANGE, Integer.class,
            properties.getCalendarCode(), from, to);
        return count != null && count > 0;
    }

    private long upsertDefinition(String calendarCode) {
        jdbc.update(INSERT_DEF, ids.nextId(), calendarCode, calendarCode + " 交易日历",
            properties.getMarketType(), properties.getSourcePolicy());
        Long pk = jdbc.queryForObject(SELECT_DEF_ID, Long.class, calendarCode);
        if (pk == null) {
            throw new IllegalStateException("日历定义写入后查不到：" + calendarCode);
        }
        return pk;
    }

    private LocalDate previousOpenBefore(String calendarCode, LocalDate from) {
        java.sql.Date previous = jdbc.queryForObject(PREVIOUS_OPEN_BEFORE, java.sql.Date.class,
            calendarCode, from);
        return previous == null ? null : previous.toLocalDate();
    }

    /**
     * 推导 {@code previous_trade_date} 与 {@code next_trade_date}：种子自带的前值优先，
     * 缺失时按同批数据里「该日之前最近的交易日」回填；首段无前值就落 NULL（不猜日期）。
     */
    static void fillTradeDates(List<SeedRow> rows, LocalDate priorOpen) {
        LocalDate running = priorOpen;
        for (SeedRow row : rows) {
            row.previous = row.seedPrevious != null ? row.seedPrevious : running;
            if (row.open()) {
                running = row.date();
            }
        }
        LocalDate nextOpen = null;
        for (int i = rows.size() - 1; i >= 0; i--) {
            SeedRow row = rows.get(i);
            row.next = nextOpen;
            if (row.open()) {
                nextOpen = row.date();
            }
        }
    }

    private void batchUpsertDays(long calendarId, List<SeedRow> rows) {
        List<Long> pks = new ArrayList<>(rows.size());
        for (SeedRow row : rows) {
            pks.add(ids.nextId());
        }
        jdbc.batchUpdate(UPSERT_DAY, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                SeedRow row = rows.get(i);
                ps.setLong(1, pks.get(i));
                ps.setLong(2, calendarId);
                ps.setDate(3, java.sql.Date.valueOf(row.date()));
                ps.setInt(4, row.open() ? 1 : 0);
                ps.setString(5, row.open() ? "1" : "0");
                // day_status 必填：默认值 OPEN 会让休市日变“开市”
                ps.setString(6, row.open() ? "OPEN" : "CLOSED");
                setDateOrNull(ps, 7, row.previous());
                setDateOrNull(ps, 8, row.next());
            }

            @Override
            public int getBatchSize() {
                return rows.size();
            }
        });
    }

    private void upsertSessions(long calendarId) {
        for (int i = 0; i < SESSION_STARTS.length; i++) {
            jdbc.update(UPSERT_SESSION, ids.nextId(), calendarId, i + 1,
                java.sql.Time.valueOf(SESSION_STARTS[i]), java.sql.Time.valueOf(SESSION_ENDS[i]));
        }
    }

    private static void setDateOrNull(PreparedStatement ps, int index, LocalDate value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.DATE);
        } else {
            ps.setDate(index, java.sql.Date.valueOf(value));
        }
    }

    /** 种子文件的一行（含推导后的前后交易日）。 */
    public static final class SeedRow {

        private final LocalDate seedDate;
        private final boolean seedOpen;
        private final LocalDate seedPrevious;
        private LocalDate previous;
        private LocalDate next;

        SeedRow(LocalDate date, boolean open, LocalDate seedPrevious) {
            this.seedDate = date;
            this.seedOpen = open;
            this.seedPrevious = seedPrevious;
        }

        public LocalDate date() {
            return seedDate;
        }

        public boolean open() {
            return seedOpen;
        }

        public LocalDate previous() {
            return previous;
        }

        public LocalDate next() {
            return next;
        }
    }

    /**
     * 导入结果。{@code defUpserts/dayUpserts/sessionUpserts} 为本次主张写入行数
     * （upsert 命中既有行时数据库行数不变，这正是幂等断言的基础）。
     */
    public record ImportResult(int defUpserts, int dayUpserts, int sessionUpserts,
                               LocalDate maxDate, int unpublishedYear, boolean skipped) {

        static ImportResult off() {
            return new ImportResult(0, 0, 0, null, -1, true);
        }
    }
}
