package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.research.data.tushare.CollectorJob;
import com.quantpf.research.data.tushare.CollectorProperties;
import com.quantpf.research.data.tushare.TushareClient;
import com.quantpf.research.data.tushare.TushareFieldMapper;
import com.quantpf.research.data.tushare.TushareRateLimiter;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DATA-05 第一批（免费日线）验收：stock_basic 只读、多标的 daily、index_daily 落 INDEX、
 * 未知标的跳过。
 *
 * <p>红线：不写 {@code quantpf_instrument}（归 DATA-06）、不碰 {@code daily_basic}/{@code trade_cal}、
 * 不改 26 路由与六键。标的先存在才采，查不到只 WARN 跳过（R7-1）。</p>
 */
class AgentDataD05CollectorTest {

    /** daily/index_daily 只有一行：trade_date=2026-12-01，vol=1000 手，amount=10500 千元。 */
    private static final String OHLCV_ONE = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20261201","10","11","9","10.5","1000","10500"]]}}
        """;

    /** 第二天的行情：用于证明 STOCK 采集不会落到同码指数上（否则会多出这一行）。 */
    private static final String OHLCV_TWO = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20261202","10","11","9","10.5","1000","10500"]]}}
        """;

    /** 2030 独立窗口：真实样本只覆盖 2026-11-27..2026-12-04，此处不得与之重叠。 */
    private static final String OHLCV_2030_TWO = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20300103","10","11","9","10.5","1000","10500"]]}}
        """;

    private static final String OHLCV_2030 = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20300102","10","11","9","10.5","1000","10500"]]}}
        """;

    /** stock_basic 只用来做“上游是否存在”的只读校验。 */
    private static final String STOCK_BASIC_TWO = """
        {"code":0,"data":{"fields":["ts_code","name","industry","market","list_date"],
          "items":[["000001.SZ","平安银行","银行","主板","19910403"],
                   ["600000.SH","浦发银行","银行","主板","19991110"]]}}
        """;

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    /** 固定时钟 + 空睡眠：index_daily 的 60s 限流不真等。 */
    private static TushareRateLimiter noWaitLimiter() {
        return new TushareRateLimiter(Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), ZoneOffset.UTC),
            seconds -> { });
    }

    private static MarketBarMapper mapperOf(DataSource ds, SqlSession session) {
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("d05", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        session.getConfiguration().addMapper(MarketBarMapper.class);
        return session.getMapper(MarketBarMapper.class);
    }

    @Test
    @DisplayName("T05-0 stock_basic 只读：解析上游清单，instrument 表零写入")
    void stockBasicIsReadOnly() {
        var jdbc = new JdbcTemplate(ds());
        long before = count(jdbc, "SELECT COUNT(*) FROM quantpf_instrument");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.stockBasic("L")).thenReturn(JsonMapper.builder().build().readTree(STOCK_BASIC_TWO));
        var job = new CollectorJob(new CollectorProperties(), client, noWaitLimiter(),
            new TushareFieldMapper(), null, jdbc, new Snowflake(7, 3), null, null);

        Set<String> universe = job.fetchStockUniverse();
        long after = count(jdbc, "SELECT COUNT(*) FROM quantpf_instrument");
        assertTrue(universe.contains("000001.SZ"));
        assertTrue(universe.contains("600000.SH"));
        assertEquals(before, after, "stock_basic 只读，禁止写 quantpf_instrument（归 DATA-06）");
        System.out.println("EVIDENCE-D05-1 DATASET=D12 SOURCE=stock_basic ROWS=" + universe.size()
            + " INSTRUMENT_WRITES=0");
    }

    @Test
    @DisplayName("T05-1 daily 多标的：2 只个股各 1 行，落 market_bar，instrument 零写入")
    void multiSymbolDaily() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        var ids = new Snowflake(17, 3);
        Long szse = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE instrument_code='000001' "
            + "AND exchange_code='SZSE' AND asset_class='STOCK' AND status='ACTIVE'", Long.class);
        Long sse = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE instrument_code='600000' "
            + "AND exchange_code='SSE' AND asset_class='STOCK' AND status='ACTIVE'", Long.class);
        Assumptions.assumeTrue(szse != null && sse != null, "缺少 000001.SZ / 600000.SH 测试标的");
        long instrumentBefore = count(jdbc, "SELECT COUNT(*) FROM quantpf_instrument");
        Long barPkBefore = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);

        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.stockBasic("L")).thenReturn(JsonMapper.builder().build().readTree(STOCK_BASIC_TWO));
        when(client.daily(eq("000001.SZ"), anyString(), anyString()))
            .thenReturn(JsonMapper.builder().build().readTree(OHLCV_2030));
        when(client.daily(eq("600000.SH"), anyString(), anyString()))
            .thenReturn(JsonMapper.builder().build().readTree(OHLCV_2030));
        var props = new CollectorProperties();
        props.setEnabled(true);
        props.setInstruments(List.of("000001.SZ", "600000.SH"));
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder()
            .build(configuration(ds)).openSession()) {
            MarketBarMapper barMapper = mapperOf(ds, session);
            var job = new CollectorJob(props, client, noWaitLimiter(), new TushareFieldMapper(), barMapper,
                jdbc, ids, null, null);
            assertEquals(2, job.run(), "两只标的各写 1 行");
            session.commit();
            long rows = count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar WHERE bar_time='2030-01-02 00:00:00' "
                + "AND pk_id>" + barPkBefore + " AND instrument_id IN (" + szse + "," + sse + ")");
            long perSymbol = count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar "
                + "WHERE bar_time='2030-01-02 00:00:00' AND pk_id>" + barPkBefore
                + " AND instrument_id=" + szse);
            assertEquals(2, rows, "两标的共 2 行");
            assertEquals(1, perSymbol, "单标的 1 行（幂等键未串号）");
            assertEquals(instrumentBefore, count(jdbc, "SELECT COUNT(*) FROM quantpf_instrument"),
                "采集不得新增标的");
            String asOf = jdbc.queryForObject("SELECT DATE_FORMAT(MAX(available_at),'%Y-%m-%dT%H:%i:%sZ') "
                + "FROM quantpf_market_bar WHERE instrument_id IN (" + szse + "," + sse + ")", String.class);
            assertEquals(0, new java.math.BigDecimal("100000").compareTo(
                jdbc.queryForObject("SELECT volume FROM quantpf_market_bar WHERE instrument_id=? "
                    + "AND bar_time='2030-01-02 00:00:00' AND pk_id>?", java.math.BigDecimal.class,
                    szse, barPkBefore)),
                "vol×100 单位换算");
            System.out.println("EVIDENCE-D05-2 DATASET=D1 SOURCE=daily ROWS=" + rows + " ASOF=" + asOf
                + " SYMBOLS=2");
        } finally {
            // 只删本用例新插入的行（pk_id 大于用例前的最大 pk），不得按 instrument+时间批量删，
            // 否则会抹掉库里已落地的真实样本（R12 真实数据保留要求）
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id>? AND instrument_id IN (?,?)",
                barPkBefore, szse, sse);
        }
    }

    @Test
    @DisplayName("T05-2 index_daily 落 INDEX；000001.SH 不得落到 000001.SZ 个股（T04-9 反向）")
    void indexDailyAndReverseLookup() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        var ids = new Snowflake(23, 7);
        long hs300 = ids.nextId();
        long sseComposite = ids.nextId();
        Long szseStock = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE instrument_code='000001' "
            + "AND exchange_code='SZSE' AND asset_class='STOCK' AND status='ACTIVE'", Long.class);
        Assumptions.assumeTrue(szseStock != null, "缺少 000001.SZ 个股");
        Long barPkBefore = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);
        try {
            seedIndexInstrument(jdbc, hs300, "000905", "中证500");
            seedIndexInstrument(jdbc, sseComposite, "000001", "上证指数");

            var client = mock(TushareClient.class);
            when(client.available()).thenReturn(true);
            when(client.indexDaily(eq("000905.SH"), anyString(), anyString()))
                .thenReturn(JsonMapper.builder().build().readTree(OHLCV_2030));
            when(client.indexDaily(eq("000001.SH"), anyString(), anyString()))
                .thenReturn(JsonMapper.builder().build().readTree(OHLCV_2030));
            var props = new CollectorProperties();
            props.setEnabled(true);
            props.setIndexInstruments(List.of("000905.SH", "000001.SH"));
            try (SqlSession session = new MybatisSqlSessionFactoryBuilder()
                .build(configuration(ds)).openSession()) {
                MarketBarMapper barMapper = mapperOf(ds, session);
                var job = new CollectorJob(props, client, noWaitLimiter(), new TushareFieldMapper(), barMapper,
                    jdbc, ids, null, null);
                assertEquals(2, job.collectIndexDaily(), "两个指数各写 1 行");
                session.commit();

                long indexRows = count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar "
                    + "WHERE bar_time='2030-01-02 00:00:00' AND pk_id>" + barPkBefore
                    + " AND instrument_id IN (" + hs300 + "," + sseComposite + ")");
                assertEquals(2, indexRows);
                assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar "
                    + "WHERE bar_time='2030-01-02 00:00:00' AND pk_id>" + barPkBefore
                    + " AND instrument_id=" + szseStock),
                    "上证指数行情不得写到同码个股（000001.SZ）");
                assertEquals("INDEX", jdbc.queryForObject(
                    "SELECT asset_class FROM quantpf_instrument WHERE pk_id=?", String.class, sseComposite),
                    "采集不得改标的资产类");

                // 反向用例（T04-9 的镜像）：把 000001.SH 当个股采，必须因“SSE 无该 STOCK”整条跳过，
                // 且不得把 2026-12-02 这行写进同码指数（否则说明 asset_class 过滤被绕过）
                when(client.daily(eq("000001.SH"), anyString(), anyString()))
                    .thenReturn(JsonMapper.builder().build().readTree(OHLCV_2030_TWO));
                props.setInstruments(List.of("000001.SH"));
                props.setIndexInstruments(List.of());
                assertEquals(0, job.run(), "000001.SH 不是 STOCK，必须跳过");
                assertEquals(0, count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar "
                        + "WHERE bar_time='2030-01-03 00:00:00' AND instrument_id IN (" + hs300 + ","
                        + sseComposite + ")"),
                    "STOCK 采集不得落到指数标的上");

                String asOf = jdbc.queryForObject("SELECT DATE_FORMAT(MAX(available_at),'%Y-%m-%dT%H:%i:%sZ') "
                    + "FROM quantpf_market_bar WHERE instrument_id IN (" + hs300 + "," + sseComposite + ")",
                    String.class);
                System.out.println("EVIDENCE-D05-3 DATASET=D1 SOURCE=index_daily ROWS=" + indexRows
                    + " ASOF=" + asOf + " REVERSE=000001.SH->INDEX_ONLY");
            }
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE instrument_id IN (?,?)", hs300, sseComposite);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id IN (?,?)", hs300, sseComposite);
        }
    }

    @Test
    @DisplayName("T05-3 未知标的：查不到只 WARN 跳过，零写入、零 daily 请求")
    void unknownSymbolSkipped() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long barsBefore = count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar");
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        // 上游清单为空（权限缺失/空列表）：退化为不过滤，仍靠本地解析兜底
        when(client.stockBasic("L")).thenReturn(JsonMapper.builder().build()
            .readTree("{\"code\":0,\"data\":{\"fields\":[\"ts_code\"],\"items\":[]}}"));
        var props = new CollectorProperties();
        props.setEnabled(true);
        props.setInstruments(List.of("999999.SH"));
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder()
            .build(configuration(ds)).openSession()) {
            var job = new CollectorJob(props, client, noWaitLimiter(), new TushareFieldMapper(),
                mapperOf(ds, session), jdbc, new Snowflake(27, 5), null, null);
            assertEquals(0, job.run(), "本地无该标的必须跳过");
            session.commit();
        }
        verify(client, never()).daily(anyString(), anyString(), anyString());
        assertEquals(barsBefore, count(jdbc, "SELECT COUNT(*) FROM quantpf_market_bar"), "不得写库");
        System.out.println("EVIDENCE-D05-4 DATASET=D1 SOURCE=daily ROWS=0 SKIP=unresolved-symbol"
            + " DAILY_CALLS=0");
    }

    private static MybatisConfiguration configuration(DataSource ds) {
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("d05", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        return configuration;
    }

    private static void seedIndexInstrument(JdbcTemplate jdbc, long pk, String code, String name) {
        jdbc.update("""
            INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                exchange_code,instrument_name,currency,status,created_at,updated_at)
            VALUES (?,?,?,'INDEX','CN_STOCK','INDEX','SSE',?,'CNY','ACTIVE',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
            """, pk, pk, code, name);
    }

    private static long count(JdbcTemplate jdbc, String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value == null ? 0 : value;
    }
}
