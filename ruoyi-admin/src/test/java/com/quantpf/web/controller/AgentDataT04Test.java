package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.quantpf.domain.entity.MarketBar;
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
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DATA-04（R8）采集侧验收：限流、字段映射、开关分支、CollectorJob 真幂等、
 * UTC 时间漂移、单位换算、tsCode 交易所解析、created_at 不被覆盖。
 *
 * <p>硬线：断言必须跨来源（被测方法输出 vs 直查 SQL），禁止常量比常量、禁止自写等价 SQL
 * 代替被测对象；连库用例 seed 用 try/finally 真删，且共用同一个 DataSource 实例。</p>
 */
class AgentDataT04Test {

    /** Tushare daily 默认字段不含 turnover_rate（它在 daily_basic），本轮不接 → 该列为 NULL 是预期。 */
    private static final String DAILY_2030_V1 = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20300102","10","11","9","10.5","1000","10500"]]}}
        """;

    private static final String DAILY_2030_V2 = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20300102","30","31","29","30.5","1000","10500"]]}}
        """;

    private static final String STOCK_BASIC_EMPTY = """
        {"code":0,"data":{"fields":["ts_code"],"items":[]}}
        """;

    private static final String DAILY_NO_RATE = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20261201","10","11","9","10.5","1000","10500"],
                   ["20261202","10.5","12","10","11.5","1200","13000"],
                   ["20261203","11.5","13","11","12.5","1300","15000"]]}}
        """;

    /** 第二轮同三天、收盘价整体上移：用来证明 updateById 真的更新了行情列。 */
    private static final String DAILY_NO_RATE_V2 = """
        {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
          "items":[["20261201","30","31","29","30.5","1000","10500"],
                   ["20261202","30.5","32","30","31.5","1200","13000"],
                   ["20261203","31.5","33","31","32.5","1300","15000"]]}}
        """;

    private static JsonMapper json() {
        return JsonMapper.builder().build();
    }

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    private static MarketBarMapper mapperOf(DataSource ds, SqlSession session) {
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("t04", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        return session.getMapper(MarketBarMapper.class);
    }

    @Test
    @DisplayName("T04-1 index_daily 第二次调用被推迟 60 秒（可注入时钟，不真 sleep）")
    void rateLimitIndexDaily() {
        var clock = new MutableClock(Instant.parse("2026-12-05T00:00:00Z"));
        AtomicLong slept = new AtomicLong();
        var limiter = new TushareRateLimiter(clock, slept::addAndGet);
        long first = limiter.acquire("index_daily");
        clock.advanceSeconds(10);
        long second = limiter.acquire("index_daily");
        clock.advanceSeconds(60);
        long third = limiter.acquire("index_daily");
        assertEquals(0, first);
        assertEquals(50, second, "已过 10s，应再等 50s");
        assertEquals(50, third, "槽位每次前推 60s，立即再调仍需等到下一个槽位");
        assertEquals(100, slept.get(), "累计只等 100s");
        assertEquals(60, 10 + second, "第 1→2 次实际间隔 60s");
        assertEquals(60, 60 + third - second, "第 2→3 次实际间隔 60s");
        System.out.println("EVIDENCE-T04-1 INTERFACE=index_daily FIRST=" + first + " SECOND=" + second
            + " THIRD=" + third + " INTERVAL=60 CLOCK=injected");
    }

    @Test
    @DisplayName("T04-16 分接口限频：daily 1s、index_daily 60s、trade_cal/daily_basic 3600s（注入时钟计数，不 sleep）")
    void perInterfaceIntervals() {
        var clock = new MutableClock(Instant.parse("2026-12-05T00:00:00Z"));
        AtomicLong slept = new AtomicLong();
        var limiter = new TushareRateLimiter(clock, slept::addAndGet);
        assertEquals(0, limiter.acquire("daily"));
        assertEquals(1, limiter.acquire("daily"), "daily 高频：同刻再调只等 1s");
        assertEquals(0, limiter.acquire("trade_cal"));
        assertEquals(3600, limiter.acquire("trade_cal"), "trade_cal 1 次/小时");
        assertEquals(0, limiter.acquire("daily_basic"));
        assertEquals(3600, limiter.acquire("daily_basic"), "daily_basic 1 次/小时");
        assertEquals(0, limiter.acquire("index_daily"));
        assertEquals(60, limiter.acquire("index_daily"), "index_daily 1 次/分钟");
        assertEquals(1 + 3600 + 3600 + 60, slept.get(), "累计等待来自各接口槽位，无真实 sleep");
        System.out.println("EVIDENCE-T04-16 DAILY=1 INDEX_DAILY=60 TRADE_CAL=3600 DAILY_BASIC=3600"
            + " SLEPT_TOTAL=" + slept.get());
    }

    @Test
    @DisplayName("T04-15 限流原子：8 线程同一时刻抢 index_daily，槽位只能按 60s 递推")
    void rateLimiterIsAtomic() throws Exception {
        int threads = 8;
        long min = 60;
        Clock fixed = Clock.fixed(Instant.parse("2026-12-05T00:00:00Z"), ZoneOffset.UTC);
        AtomicLong slept = new AtomicLong();
        // 固定时钟 + 空睡眠：若实现是 check-then-act，多线程会读到同一个旧槽位并返回相同 wait
        var limiter = new TushareRateLimiter(fixed, slept::addAndGet);
        List<Long> waits = Collections.synchronizedList(new ArrayList<>());
        CyclicBarrier barrier = new CyclicBarrier(threads);
        CountDownLatch done = new CountDownLatch(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        for (int i = 0; i < threads; i++) {
            pool.submit(() -> {
                try {
                    barrier.await(10, TimeUnit.SECONDS);
                    waits.add(limiter.acquire("index_daily"));
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                } finally {
                    done.countDown();
                }
            });
        }
        assertTrue(done.await(20, TimeUnit.SECONDS), "并发用例未在 20s 内完成");
        pool.shutdownNow();

        List<Long> sorted = new ArrayList<>(waits);
        Collections.sort(sorted);
        assertEquals(threads, sorted.size());
        assertEquals(0L, sorted.get(0), "第一个必然不等待");
        assertEquals((long) min, sorted.get(1) - sorted.get(0), "相邻槽位间隔必须恰好 60s");
        long sum = sorted.stream().mapToLong(Long::longValue).sum();
        assertEquals(min * threads * (threads - 1) / 2, sum, "8 个槽位总等待应是 60×(0+1+…+7)");
        assertEquals(threads, sorted.stream().distinct().count(), "8 个线程必须拿到 8 个不同槽位");
        assertEquals(sum, slept.get(), "实际睡眠总量应等于槽位等待总和");

        long minInterval = Long.MAX_VALUE;
        for (int i = 1; i < sorted.size(); i++) {
            minInterval = Math.min(minInterval, sorted.get(i) - sorted.get(i - 1));
        }
        assertTrue(minInterval >= 60, "并发下出现 <60s 的调用间隔，限流被打穿");
        System.out.println("EVIDENCE-T04-15 CONCURRENT_CALLS=" + threads + " DISTINCT_SLOTS="
            + sorted.stream().distinct().count() + " MIN_INTERVAL=" + minInterval + " SUM_WAIT=" + sum);
    }

    @Test
    @DisplayName("T04-2 daily 3 行 → 3 个 MarketBar，三列非空")
    void fieldMapping() {
        var mapper = new TushareFieldMapper();
        var data = json().readTree(DAILY_NO_RATE).path("data");
        var items = data.path("items");
        var fields = data.path("fields");
        int count = 0;
        MarketBar first = null;
        for (var row : items) {
            MarketBar bar = mapper.toMarketBar(fields, row, 9L, LocalDateTime.of(2026, 12, 5, 0, 0));
            assertNotNull(bar.getAvailableAt());
            assertNotNull(bar.getAdjustFlag());
            if (first == null) {
                first = bar;
            }
            count++;
        }
        assertEquals(3, count);
        assertEquals(0, first.getClosePrice().compareTo(new BigDecimal("10.5")));
        // daily 默认字段不含 turnover_rate：不得伪造 0
        assertNull(first.getTurnoverRate(), "turnover_rate 不在 daily 字段里，必须是 NULL 而非 0");
        System.out.println("EVIDENCE-T04-2 MAPPED=" + count + " TURNOVER_RATE=" + first.getTurnoverRate()
            + " AVAILABLE_AT=" + first.getAvailableAt() + " ADJUST=" + first.getAdjustFlag());
    }

    @Test
    @DisplayName("T04-4 关闭态直接返回 0；开启但标的为空也返回 0 且不发请求")
    void disabledCollector() {
        var props = new CollectorProperties();
        var job = new CollectorJob(props, new TushareClient("dummy"), new TushareRateLimiter(),
            new TushareFieldMapper(), null, null, null);
        assertEquals(0, job.run());
        assertFalse(props.isEnabled());

        var enabled = new CollectorProperties();
        enabled.setEnabled(true);
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        var enabledJob = new CollectorJob(enabled, client, new TushareRateLimiter(), new TushareFieldMapper(),
            null, null, null);
        assertEquals(0, enabledJob.run(), "instruments 为空时不得采集");
        verify(client, never()).daily(anyString(), anyString(), anyString());
        System.out.println("EVIDENCE-T04-4 DISABLED_RUNS=0 ENABLED_EMPTY_INSTRUMENTS_RUNS=0 NETWORK_CALLS=0");
    }

    @Test
    @DisplayName("T04-5 无 token：开启态空转，只 WARN 不抛错")
    void contextWithoutToken() {
        var props = new CollectorProperties();
        props.setEnabled(true);
        props.setInstruments(List.of("000001.SZ"));
        var job = new CollectorJob(props, new TushareClient(""), new TushareRateLimiter(),
            new TushareFieldMapper(), null, null, null);
        assertEquals(0, job.run(), "无 token 时必须空转");
        System.out.println("EVIDENCE-T04-5 TOKEN=absent ENABLED=true RUNS=0");
    }

    @Test
    @DisplayName("T04-6 CollectorJob 真测：首轮 3 insert、次轮 3 updateById，run() 返回 3")
    @SuppressWarnings("unchecked")
    void collectorJobRealIdempotency() {
        var props = new CollectorProperties();
        props.setEnabled(true);
        props.setBackfillDays(5);
        props.setInstruments(List.of("000001.SZ"));

        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.daily(eq("000001.SZ"), anyString(), anyString()))
            .thenReturn(json().readTree(DAILY_NO_RATE));

        // 只 mock 解析这一步：解析必须带 asset_class + 交易所（000001.SZ → 000001/SZSE/STOCK），否则指数会串号
        var jdbc = mock(JdbcTemplate.class);
        doReturn(List.of(7L)).when(jdbc).query(anyString(),
            org.mockito.ArgumentMatchers.<RowMapper<Long>>any(),
            eq("000001"), eq("STOCK"), eq("SZSE"), eq("SZSE"));

        var limiter = mock(TushareRateLimiter.class);
        when(limiter.acquire("daily")).thenReturn(0L);
        var fieldMapper = new TushareFieldMapper();
        var barMapper = mock(MarketBarMapper.class);
        when(barMapper.selectOne(any(QueryWrapper.class))).thenReturn(null);

        var job = new CollectorJob(props, client, limiter, fieldMapper, barMapper, jdbc,
            new Snowflake(9, 3), null, null);

        int firstRun = job.run();
        var inserted = org.mockito.ArgumentCaptor.forClass(MarketBar.class);
        verify(barMapper, times(3)).insert(inserted.capture());
        verify(barMapper, never()).updateById(any(MarketBar.class));
        assertEquals(3, firstRun, "首轮应写 3 行");
        assertEquals(0, new BigDecimal("100000").compareTo(inserted.getAllValues().get(0).getVolume()),
            "vol=1000 手 → volume=100000 股");
        assertEquals(0, new BigDecimal("10500000").compareTo(inserted.getAllValues().get(0).getTurnover()),
            "amount=10500 千元 → turnover=10500000 元");
        assertNull(inserted.getAllValues().get(0).getTurnoverRate(), "不得把缺列填 0");

        // 第二轮：唯一键命中既有行 → 走 updateById
        MarketBar existing = new MarketBar();
        existing.setId(99L);
        when(barMapper.selectOne(any(QueryWrapper.class))).thenReturn(existing);
        clearInvocations(barMapper);

        int secondRun = job.run();
        var updated = org.mockito.ArgumentCaptor.forClass(MarketBar.class);
        verify(barMapper, times(3)).updateById(updated.capture());
        verify(barMapper, never()).insert(any(MarketBar.class));
        assertEquals(3, secondRun, "次轮应更新 3 行");
        assertNull(updated.getAllValues().get(0).getCreatedAt(), "created_at 必须置空交给 NOT_NULL 策略跳过");
        System.out.println("EVIDENCE-T04-6 INSERT=3 UPDATE=3 RETURN=" + secondRun
            + " VOLUME=" + inserted.getAllValues().get(0).getVolume()
            + " TURNOVER=" + inserted.getAllValues().get(0).getTurnover());
    }

    @Test
    @DisplayName("T04-7 连库：bar_time 精确落 '2026-12-01 00:00:00'，漂移 0 秒")
    void barTimeNoDrift() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
        Assumptions.assumeTrue(instrument != null, "无 instrument");
        long pk = new Snowflake(15, 7).nextId();
        LocalDateTime barTime = LocalDateTime.of(2030, 1, 2, 0, 0);
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder()
            .build(configuration(ds)).openSession()) {
            MarketBarMapper mapper = mapperOf(ds, session);
            MarketBar bar = new MarketBar();
            bar.setId(pk);
            bar.setInstrumentId(instrument);
            bar.setTimeframe("DAY");
            bar.setBarTime(barTime);
            bar.setOpenPrice(new BigDecimal("1"));
            bar.setHighPrice(new BigDecimal("2"));
            bar.setLowPrice(new BigDecimal("0.5"));
            bar.setClosePrice(new BigDecimal("1.5"));
            bar.setVolume(new BigDecimal("100"));
            bar.setTurnover(new BigDecimal("150"));
            bar.setAvailableAt(LocalDateTime.of(2030, 1, 2, 8, 0));
            bar.setAdjustFlag("none");
            bar.setSource("tushare");
            bar.setCreatedAt(LocalDateTime.of(2030, 1, 2, 8, 0));
            mapper.insert(bar);
            session.commit();

            String stored = jdbc.queryForObject(
                "SELECT DATE_FORMAT(bar_time,'%Y-%m-%d %H:%i:%s') FROM quantpf_market_bar WHERE pk_id=?",
                String.class, pk);
            long drift = Math.abs(Duration.between(LocalDateTime.of(2030, 1, 2, 0, 0),
                LocalDateTime.parse(stored.replace(' ', 'T'))).getSeconds());
            assertEquals("2030-01-02 00:00:00", stored, "bar_time 被时区漂移");
            assertEquals(0, drift, "漂移必须为 0 秒");
            System.out.println("EVIDENCE-T04-7 BAR_TIME='" + stored + "' DRIFT=" + drift);
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id=?", pk);
        }
    }

    @Test
    @DisplayName("T04-8 单位换算精确：vol=1000 → 100000 股；amount=10500 → 10500000 元")
    void unitConversion() {
        var mapper = new TushareFieldMapper();
        JsonNode data = json().readTree(DAILY_NO_RATE).path("data");
        MarketBar bar = mapper.toMarketBar(data.path("fields"), data.path("items").get(0), 1L,
            LocalDateTime.of(2026, 12, 5, 0, 0));
        assertEquals(0, new BigDecimal("100000").compareTo(bar.getVolume()));
        assertEquals(0, new BigDecimal("10500000").compareTo(bar.getTurnover()));
        System.out.println("EVIDENCE-T04-8 VOL=" + 1000 + " VOLUME=" + bar.getVolume()
            + " AMOUNT=" + 10500 + " TURNOVER=" + bar.getTurnover());
    }

    @Test
    @DisplayName("T04-10 连库：第二轮更新后 created_at 保持不变，行情列已更新")
    void createdAtNotOverwritten() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        long pk = new Snowflake(29, 5).nextId();
        String code = "T" + (pk % 1000000);
        String tsCode = code + ".SH";
        long barPk = pk + 1;
        Long before = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);
        var config = configuration(ds);
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(config).openSession()) {
            MarketBarMapper barMapper = mapperOf(ds, session);
            jdbc.update("""
                INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,asset_class,
                    exchange_code,instrument_name,currency,status,created_at,updated_at)
                VALUES (?,?,?,'STOCK','CN_STOCK','STOCK','SSE','T04-10','CNY','ACTIVE',UTC_TIMESTAMP(3),
                    UTC_TIMESTAMP(3))
                """, pk, pk, code);
            jdbc.update("""
                INSERT INTO quantpf_market_bar(pk_id,instrument_id,timeframe,bar_time,open_price,high_price,
                    low_price,close_price,volume,turnover,adjust_flag,available_at,created_at,source)
                VALUES (?,?,'DAY','2030-01-02 00:00:00',10,11,9,10.5,1000,10500,'none',
                    '2030-01-02 00:00:00','2030-01-01 00:00:00','tushare')
                """, barPk, pk);
            var client = mock(TushareClient.class);
            when(client.available()).thenReturn(true);
            when(client.stockBasic(anyString())).thenReturn(json().readTree(STOCK_BASIC_EMPTY));
            when(client.daily(eq(tsCode), anyString(), anyString()))
                .thenReturn(json().readTree(DAILY_2030_V1))
                .thenReturn(json().readTree(DAILY_2030_V2));
            var props = new CollectorProperties();
            props.setEnabled(true);
            props.setBackfillDays(5);
            props.setInstruments(List.of(tsCode));
            var job = new CollectorJob(props, client, new TushareRateLimiter(), new TushareFieldMapper(),
                barMapper, jdbc, new Snowflake(29, 3), null, null);

            assertEquals(1, job.run(), "首轮命中已存在行（更新）");
            session.commit();
            String createdAt1 = created(jdbc, barPk);
            assertEquals(1, job.run(), "次轮同样命中同一行");
            session.commit();
            String createdAt2 = created(jdbc, barPk);
            BigDecimal close = jdbc.queryForObject(
                "SELECT close_price FROM quantpf_market_bar WHERE pk_id=?", BigDecimal.class, barPk);
            assertEquals(createdAt1, createdAt2, "created_at 被 updateById 覆盖了");
            assertEquals(0, new BigDecimal("30.5").compareTo(close), "行情列应被更新");
            System.out.println("EVIDENCE-T04-10 CREATED_AT_STABLE=true FIRST=" + createdAt1
                + " SECOND=" + createdAt2 + " CLOSE=" + close);
        } finally {
            // 只清本用例新建的行与标的（禁止按 instrument_id 或真实交易日批量删）
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id>?", before);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", pk);
        }
    }

    private static String created(JdbcTemplate jdbc, long barPk) {
        return jdbc.queryForObject(
            "SELECT DATE_FORMAT(created_at,'%Y-%m-%d %H:%i:%s') FROM quantpf_market_bar WHERE pk_id=?",
            String.class, barPk);
    }

    private static MybatisConfiguration configuration(DataSource ds) {
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("t04", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        return configuration;
    }

    /** 可推进时钟，避免依赖真实时间。 */
    private static final class MutableClock extends Clock {

        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advanceSeconds(long seconds) {
            this.now = now.plusSeconds(seconds);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
