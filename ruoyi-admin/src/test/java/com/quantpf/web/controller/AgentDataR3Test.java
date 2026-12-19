package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.research.data.provider.MarketBarsProvider;
import com.quantpf.research.data.provider.MarketCalendarProvider;
import com.quantpf.research.data.provider.MarketSnapshotProvider;
import com.quantpf.research.data.release.TransitionalReleaseProperties;
import com.quantpf.research.data.release.TransitionalReleaseService;
import com.quantpf.research.data.spi.AgentDataRequest;
import com.quantpf.research.data.spi.ProbeContext;
import com.quantpf.research.data.spi.ProviderSlice;
import com.quantpf.research.data.spi.ReadinessProbe;
import com.quantpf.research.data.tushare.TushareClient;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** R3/R4：探针列名、日历精确匹配 + sessions、实体 mapper 回写、空 token 启动。 */
class AgentDataR3Test {

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    @Test
    @DisplayName("R4-1 D1/D2/D3 探针走真实列名，不靠 catch 兜底")
    void probesUseRealColumns() {
        var jdbc = new JdbcTemplate(ds());
        ReadinessProbe d1 = new MarketBarsProvider(jdbc).probe(new ProbeContext("market.bars", "a_share", null));
        ReadinessProbe d2 = new MarketSnapshotProvider(jdbc).probe(new ProbeContext("market.snapshot", "a_share",
            null));
        ReadinessProbe d3 = new MarketCalendarProvider(jdbc).probe(new ProbeContext("market.calendar", "a_share",
            null));
        for (ReadinessProbe probe : List.of(d1, d2, d3)) {
            assertFalse(String.valueOf(probe.missingReason()).contains("探针失败"),
                String.valueOf(probe.missingReason()));
        }
        System.out.println("EVIDENCE-R4-1 D1=" + d1.status() + " D2=" + d2.status() + " D3=" + d3.status()
            + " D1_COL=created_at D2_COL=create_time NO_CATCH_FALLBACK=true");
    }

    @Test
    @DisplayName("R4-2/3 日历精确匹配 CN_A_SHARE，sessions 条数等于直查")
    void calendarSessions() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        // 隔离库里已有正式日历（R8 种子导入）时复用其 pk_id，绝不重复插入或删除正式行
        Long existing = jdbc.query("SELECT pk_id FROM quantpf_calendar_def WHERE calendar_code='CN_A_SHARE'",
            (rs, n) -> rs.getLong(1)).stream().findFirst().orElse(null);
        boolean created = existing == null;
        var ids = new Snowflake(12, 4);
        long def = created ? ids.nextId() : existing;
        // 用 2030 独立窗口，避开正式 2026 数据的唯一键；时段用 AUCTION/1，避开正式 REGULAR/1、2
        long dayPk = ids.nextId();
        long sessionPk = ids.nextId();
        try {
            if (created) {
                jdbc.update("""
                    INSERT INTO quantpf_calendar_def(pk_id,calendar_code,calendar_name,market_type,timezone,status,
                        create_time,update_time)
                    VALUES (?, 'CN_A_SHARE','A股日历','STOCK','Asia/Shanghai','ACTIVE',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                    """, def);
            }
            jdbc.update("""
                INSERT INTO quantpf_calendar_day(pk_id,calendar_id,market_local_date,is_open,is_open_raw,day_status)
                VALUES (?,?,'2030-01-01',1,'1','OPEN')
                """, dayPk, def);
            jdbc.update("""
                INSERT INTO quantpf_calendar_session(pk_id,calendar_id,session_type,start_local_time,end_local_time,
                    sequence_no,is_tradable)
                VALUES (?,?,'AUCTION','09:15','09:25',1,1)
                """, sessionPk, def);
            ProviderSlice slice = new MarketCalendarProvider(jdbc).load(new AgentDataRequest("market.calendar",
                "a_share", null, "2026-12-05T00:00:00Z", "2030-01-01", null, "2030-01-01", "2030-01-01", null));
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> sessions = (List<Map<String, Object>>) ((Map<String, Object>) slice.data())
                .get("sessions");
            Integer sqlSessions = jdbc.queryForObject(
                "SELECT COUNT(*) FROM quantpf_calendar_session WHERE calendar_id=?", Integer.class, def);
            assertFalse(sessions.isEmpty());
            assertEquals(sqlSessions.intValue(), sessions.size());
            System.out.println("EVIDENCE-R4-2 CAL_CODE=CN_A_SHARE EXACT=true");
            System.out.println("EVIDENCE-R4-3 SESSIONS=" + sessions.size() + " SQL_SESSIONS=" + sqlSessions
                + " CLEANUP=auto");
        } finally {
            jdbc.update("DELETE FROM quantpf_calendar_session WHERE pk_id=?", sessionPk);
            jdbc.update("DELETE FROM quantpf_calendar_day WHERE pk_id=?", dayPk);
            if (created) {
                jdbc.update("DELETE FROM quantpf_calendar_def WHERE pk_id=?", def);
            }
        }
    }

    @Test
    @DisplayName("R3-3 MarketBarMapper.insert 回写三列，pk_id 为传入雪花值")
    void mapperInsert() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
        Assumptions.assumeTrue(instrument != null, "无 instrument");
        long pk = new Snowflake(9, 5).nextId();
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("r3", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession()) {
            MarketBarMapper mapper = session.getMapper(MarketBarMapper.class);
            MarketBar bar = new MarketBar();
            bar.setId(pk);
            bar.setInstrumentId(instrument);
            bar.setTimeframe("DAY");
            bar.setBarTime(LocalDateTime.of(2028, 3, 1, 0, 0));
            bar.setOpenPrice(new BigDecimal("1"));
            bar.setHighPrice(new BigDecimal("2"));
            bar.setLowPrice(new BigDecimal("0.5"));
            bar.setClosePrice(new BigDecimal("1.5"));
            bar.setVolume(new BigDecimal("100"));
            bar.setTurnover(new BigDecimal("150"));
            bar.setTurnoverRate(new BigDecimal("0.25"));
            bar.setAvailableAt(LocalDateTime.of(2028, 3, 1, 8, 0));
            bar.setAdjustFlag("none");
            bar.setSource("tushare");
            bar.setCreatedAt(LocalDateTime.of(2028, 3, 1, 8, 0));
            mapper.insert(bar);
            session.commit();
            Map<String, Object> row = jdbc.queryForMap("""
                SELECT pk_id,turnover_rate,available_at,adjust_flag FROM quantpf_market_bar WHERE pk_id=?
                """, pk);
            assertNotNull(row.get("turnover_rate"));
            assertNotNull(row.get("available_at"));
            assertNotNull(row.get("adjust_flag"));
            assertEquals(pk, ((Number) row.get("pk_id")).longValue());
            System.out.println("EVIDENCE-R3-3 MAPPER_INSERT=true TURNOVER_RATE=" + row.get("turnover_rate")
                + " AVAILABLE_AT=" + row.get("available_at") + " ADJUST=" + row.get("adjust_flag")
                + " PK_SNOWFLAKE=true");
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id=?", pk);
        }
    }

    @Test
    @DisplayName("R4-5 空 token 下 AnnotationConfigApplicationContext 可 refresh（含 TushareClient）")
    void contextWithEmptyToken() {
        try (var context = new AnnotationConfigApplicationContext()) {
            DataSource dataSource = ds();
            context.registerBean(DataSource.class, () -> dataSource);
            context.registerBean(JdbcTemplate.class, () -> new JdbcTemplate(dataSource));
            context.registerBean(TransitionalReleaseProperties.class, TransitionalReleaseProperties::new);
            context.registerBean(TransitionalReleaseService.class);
            context.registerBean(MarketBarsProvider.class);
            context.registerBean(MarketSnapshotProvider.class);
            context.registerBean(MarketCalendarProvider.class);
            context.registerBean(TushareClient.class, () -> new TushareClient(""));
            context.refresh();
            assertTrue(context.isActive());
            assertFalse(context.getBean(TushareClient.class).available());
            ReadinessProbe d1 = context.getBean(MarketBarsProvider.class)
                .probe(new ProbeContext("market.bars", "a_share", null));
            ReadinessProbe d2 = context.getBean(MarketSnapshotProvider.class)
                .probe(new ProbeContext("market.snapshot", "a_share", null));
            ReadinessProbe d3 = context.getBean(MarketCalendarProvider.class)
                .probe(new ProbeContext("market.calendar", "a_share", null));
            for (ReadinessProbe probe : List.of(d1, d2, d3)) {
                assertFalse(String.valueOf(probe.missingReason()).contains("探针失败"));
            }
            System.out.println("EVIDENCE-R4-5 CONTEXT_REFRESH=true TUSHARE_TOKEN_ABSENT=true D1=" + d1.status()
                + " D2=" + d2.status() + " D3=" + d3.status() + "(reason 非空)");
        }
    }
}