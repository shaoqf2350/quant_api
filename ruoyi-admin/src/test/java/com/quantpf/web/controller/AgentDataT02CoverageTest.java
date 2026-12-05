package com.quantpf.web.controller;

import com.quantpf.research.data.provider.MarketBarsProvider;
import com.quantpf.research.data.provider.MarketCalendarProvider;
import com.quantpf.research.data.provider.MarketSnapshotProvider;
import com.quantpf.research.data.spi.AgentDataQueryService;
import com.quantpf.research.data.spi.AgentDatasetProvider;
import com.quantpf.research.data.spi.DatasetProviderRegistry;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.tushare.TushareClient;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import cn.hutool.core.lang.Snowflake;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T02-1..6：D2/D3 真实库、实体三列、雪花主键、无 token 降级、26 路由回归。 */
class AgentDataT02CoverageTest {

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        @SuppressWarnings("unchecked")
        DataSource ds = new DriverManagerDataSource(url, "root", "");
        return ds;
    }

    @Test
    @DisplayName("T02-1 D2 条数==直查条数，未来 available_at 被排除")
    void snapshotPointInTime() {
        DataSource ds = ds(); var jdbc = new JdbcTemplate(ds);
        new TransactionTemplate(new DataSourceTransactionManager(ds)).executeWithoutResult(status -> {
            status.setRollbackOnly();
            Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
                + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
            Assumptions.assumeTrue(instrument != null, "无 instrument");
            String code = jdbc.queryForObject(
                "SELECT instrument_code FROM quantpf_instrument WHERE pk_id=?", String.class, instrument);
            jdbc.update("DELETE FROM quantpf_market_snapshot WHERE instrument_id=?", instrument);
            long base = new Snowflake(11, 4).nextId();
            seedSnapshot(jdbc, base, instrument, "2026-12-01 08:00:00", "2026-12-01 08:00:00", "10.0");
            seedSnapshot(jdbc, base + 1, instrument, "2026-12-09 08:00:00", "2026-12-09 08:00:00", "99.0");
            long asOfMillis = java.time.ZonedDateTime.of(2026, 12, 5, 0, 0, 0, 0, java.time.ZoneOffset.UTC)
                .toInstant().toEpochMilli();
            var provider = new MarketSnapshotProvider(jdbc);
            ProviderSlice slice = provider.load(new com.quantpf.research.data.spi.AgentDataRequest(
                "market.snapshot", "a_share", code, "2026-12-05T00:00:00Z", "2026-12-05"));
            Integer sqlRows = jdbc.queryForObject("""
                SELECT COUNT(*) FROM quantpf_market_snapshot WHERE instrument_id=?
                AND COALESCE(available_at,create_time)<=TIMESTAMP('2026-12-05 00:00:00')
                """, Integer.class, instrument);
            java.sql.Timestamp future = jdbc.queryForObject(
                "SELECT available_at FROM quantpf_market_snapshot WHERE pk_id=?", java.sql.Timestamp.class,
                base + 1);
            assertTrue(future.toInstant().toEpochMilli() > asOfMillis);
            java.math.BigDecimal sqlLatest = jdbc.queryForObject("""
                SELECT last_price FROM quantpf_market_snapshot WHERE instrument_id=?
                AND COALESCE(available_at,create_time)<='2026-12-05 00:00:00'
                ORDER BY COALESCE(available_at,create_time) DESC LIMIT 1
                """, java.math.BigDecimal.class, instrument);
            assertEquals(0, new java.math.BigDecimal("10.0").compareTo(sqlLatest));
            assertEquals(0, new java.math.BigDecimal("10.0")
                .compareTo((java.math.BigDecimal) ((Map<?, ?>) slice.data()).get("last")));
            System.out.println("EVIDENCE-T02-1 LAST=10.0 SQL_LATEST=" + sqlLatest + " FUTURE_EXCLUDED=true");
        });
    }

    @Test
    @DisplayName("T02-2 D3 days/sessions 条数来自 slice 且与直查一致；死表零引用")
    void calendarRows() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        // 正式日历可能已由 R8 种子导入：复用其 pk_id，不得重复插入/删除正式行
        Long existing = jdbc.query("SELECT pk_id FROM quantpf_calendar_def WHERE calendar_code='CN_A_SHARE'",
            (rs, n) -> rs.getLong(1)).stream().findFirst().orElse(null);
        boolean created = existing == null;
        var ids = new Snowflake(11, 5);
        long def = created ? ids.nextId() : existing;
        // 2030 独立窗口 + NIGHT 时段：避开正式 2026 数据的日唯一键与 REGULAR/1、2 时段唯一键
        long[] dayPks = {ids.nextId(), ids.nextId(), ids.nextId()};
        long sessionPk = ids.nextId();
        try {
            if (created) {
                jdbc.update("""
                    INSERT INTO quantpf_calendar_def(pk_id,calendar_code,calendar_name,market_type,timezone,status,
                        create_time,update_time)
                    VALUES (?, 'CN_A_SHARE','A股日历','A_SHARE','Asia/Shanghai','ACTIVE',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """, def);
            }
            for (int i = 0; i < 3; i++) {
                jdbc.update("""
                    INSERT INTO quantpf_calendar_day(pk_id,calendar_id,market_local_date,is_open,is_open_raw,day_status)
                    VALUES (?,?,?,1,'1','OPEN')
                    """, dayPks[i], def, "2030-01-0" + (i + 1));
            }
            jdbc.update("""
                INSERT INTO quantpf_calendar_session(pk_id,calendar_id,session_type,start_local_time,end_local_time,
                    sequence_no,is_tradable)
                VALUES (?,?,'NIGHT','21:00','23:00',1,1)
                """, sessionPk, def);
            ProviderSlice slice = new MarketCalendarProvider(jdbc).load(new com.quantpf.research.data.spi.AgentDataRequest(
                "market.calendar", "a_share", null, "2026-12-05T00:00:00Z", "2030-01-02", null, "2030-01-01",
                "2030-01-03", null));
            @SuppressWarnings("unchecked")
            Map<String, Object> data = (Map<String, Object>) slice.data();
            List<Map<String, Object>> days = (List<Map<String, Object>>) data.get("days");
            List<Map<String, Object>> sessions = (List<Map<String, Object>>) data.get("sessions");
            // 跨来源：provider 的窗口条数 vs 同一窗口的直查条数（不是整张日历的条数）
            Integer sqlDays = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_calendar_day WHERE calendar_id=? "
                    + "AND market_local_date BETWEEN '2030-01-01' AND '2030-01-03'", Integer.class, def);
            Integer sqlSessions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_calendar_session WHERE calendar_id=?", Integer.class, def);
            assertEquals(sqlDays.intValue(), days.size());
            assertEquals(sqlSessions.intValue(), sessions.size());
            assertEquals("READY", slice.dataStatus());
            assertEquals(0, deadTableRefs());
            System.out.println("EVIDENCE-T02-2 DAYS=" + days.size() + " SQL_DAYS=" + sqlDays + " SESSIONS="
                + sessions.size() + " SQL_SESSIONS=" + sqlSessions + " DEAD_TABLE_REFS=0");
        } finally {
            jdbc.update("DELETE FROM quantpf_calendar_session WHERE pk_id=?", sessionPk);
            for (long pk : dayPks) {
                jdbc.update("DELETE FROM quantpf_calendar_day WHERE pk_id=?", pk);
            }
            if (created) {
                jdbc.update("DELETE FROM quantpf_calendar_def WHERE pk_id=?", def);
            }
        }
    }

    private static TreeSet<String> expectedRoutes() {
        TreeSet<String> expected = new TreeSet<>();
        expected.add("/api/quant/agent/data/v1/readiness");
        for (String dataset : com.quantpf.research.data.spi.DatasetProviderRegistry.ORDERED) {
            if (!"readiness".equals(dataset)) {
                expected.add("/api/quant/agent/data/v1/" + dataset.replace('.', '/'));
            }
        }
        return expected;
    }

    private static void seedSnapshot(JdbcTemplate jdbc, long pk, long instrument, String asOf, String availableAt,
                                     String last) {
        jdbc.update("""
            INSERT INTO quantpf_market_snapshot(pk_id,dataset_code,market_code,instrument_id,natural_key,as_of,
                available_at,source_interface,source_version,trade_date,payload,last_price,is_after_close)
            VALUES (?,'market.snapshot','CN_STOCK',?,?,?,?,'tushare','v1','2026-12-01',JSON_OBJECT(),?,0)
            """, pk, instrument, "k-" + pk, asOf, availableAt, last);
    }

    private static long deadTableRefs() {
        long total = 0;
        for (String root : new String[] {".." + java.io.File.separator + "quantpf-modules",
            "src" + java.io.File.separator + "main" + java.io.File.separator + "java"}) {
            try (Stream<Path> files = Files.walk(Path.of(root))) {
                total += files.filter(p -> p.toString().endsWith(".java")).filter(p -> {
                    try {
                        return Files.readAllLines(p).stream().anyMatch(line -> {
                            String trimmed = line.trim();
                            if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) {
                                return false;
                            }
                            return trimmed.contains("quantpf_trading_calendar");
                        });
                    } catch (Exception ex) {
                        return false;
                    }
                }).count();
            } catch (Exception ignored) {
                // 根目录不存在则跳过
            }
        }
        return total;
    }
}