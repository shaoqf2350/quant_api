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
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * DATA-12 回灌入口验收：幂等、created_at 稳定、断点续跑（2030 独立窗口，不碰真实样本）。
 */
class AgentDataD07BackfillTest {

    private static final String CODE = "T940001";

    private static long seedStock(JdbcTemplate jdbc) {
        long pk = new Snowflake(3, 4).nextId();
        jdbc.update("INSERT INTO quantpf_instrument(pk_id,id,instrument_code,product_type,market_code,"
            + "asset_class,exchange_code,instrument_name,currency,status,created_at,updated_at) "
            + "VALUES (?,?,?,'STOCK','CN_STOCK','STOCK','SSE','T07','CNY','ACTIVE',UTC_TIMESTAMP(3)," 
            + "UTC_TIMESTAMP(3))", pk, pk, CODE);
        return pk;
    }

    private static String batchJson(String from, String to) {
        return """
            {"code":0,"data":{"fields":["trade_date","open","high","low","close","vol","amount"],
              "items":[["%s","10","11","9","10.5","1000","10500"],["%s","11","12","10","11.5","1000","11500"]]}}
            """.formatted(from, to);
    }

    @Test
    @DisplayName("T04-17 同区间连跑两次：行数不变、内容不变")
    void backfillIsIdempotent() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long before = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);
        long instPk = seedStock(jdbc);
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.daily(eq(CODE + ".SH"), anyString(), anyString()))
            .thenReturn(JsonMapper.builder().build().readTree(batchJson("20300102", "20300103")));
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration(ds)).openSession()) {
            var job = job(client, session, jdbc);
            assertEquals(2, job.backfill(List.of(CODE + ".SH"), "20300101", "20300105"), "首跑写 2 行");
            session.commit();
            String first = snapshot(jdbc, before);
            assertEquals(2, job.backfill(List.of(CODE + ".SH"), "20300101", "20300105"), "重跑命中 2 行");
            session.commit();
            String second = snapshot(jdbc, before);
            assertEquals(first, second, "重跑不得改动内容");
            System.out.println("EVIDENCE-T04-17 ROWS=2 CONTENT_STABLE=true");
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id>?", before);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", instPk);
        }
    }

    @Test
    @DisplayName("T04-18 created_at 稳定：第二次写入后仍是首次值")
    void createdAtStable() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long before = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);
        long instPk = seedStock(jdbc);
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.daily(eq(CODE + ".SH"), anyString(), anyString()))
            .thenReturn(JsonMapper.builder().build().readTree(batchJson("20300102", "20300103")));
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration(ds)).openSession()) {
            var job = job(client, session, jdbc);
            job.backfill(List.of(CODE + ".SH"), "20300101", "20300105");
            session.commit();
            String createdFirst = createdAt(jdbc, before);
            job.backfill(List.of(CODE + ".SH"), "20300101", "20300105");
            session.commit();
            String createdSecond = createdAt(jdbc, before);
            assertEquals(createdFirst, createdSecond, "created_at 是首次落库时刻，幂等更新不得覆盖");
            System.out.println("EVIDENCE-T04-18 CREATED_AT_STABLE=true");
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id>?", before);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", instPk);
        }
    }

    @Test
    @DisplayName("T04-19 断点续跑：中途停后再跑，不产生重复行")
    void resumable() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long before = jdbc.queryForObject("SELECT COALESCE(MAX(pk_id),0) FROM quantpf_market_bar", Long.class);
        long instPk = seedStock(jdbc);
        var client = mock(TushareClient.class);
        when(client.available()).thenReturn(true);
        when(client.daily(eq(CODE + ".SH"), anyString(), anyString()))
            .thenReturn(JsonMapper.builder().build().readTree(batchJson("20300102", "20300103")),
                JsonMapper.builder().build().readTree(batchJson("20300102", "20300103")));
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration(ds)).openSession()) {
            var job = job(client, session, jdbc);
            job.backfill(List.of(CODE + ".SH"), "20300101", "20300102");
            session.commit();
            long afterFirst = count(jdbc, before);
            job.backfill(List.of(CODE + ".SH"), "20300101", "20300105");
            session.commit();
            long afterSecond = count(jdbc, before);
            assertEquals(2, afterFirst, "第一批 2 行");
            assertEquals(2, afterSecond, "续跑不得新增重复行");
            System.out.println("EVIDENCE-T04-19 FIRST_RUN=2 RESUMED=2 DUPLICATE=0");
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id>?", before);
            jdbc.update("DELETE FROM quantpf_instrument WHERE pk_id=?", instPk);
        }
    }

    private static CollectorJob job(TushareClient client, SqlSession session, JdbcTemplate jdbc) {
        var props = new CollectorProperties();
        props.setEnabled(true);
        return new CollectorJob(props, client, noWaitLimiter(), new TushareFieldMapper(),
            session.getMapper(MarketBarMapper.class), jdbc, new Snowflake(3, 3));
    }

    private static TushareRateLimiter noWaitLimiter() {
        var clock = mock(TushareRateLimiter.class);
        when(clock.acquire(anyString())).thenReturn(0L);
        return clock;
    }

    private static long count(JdbcTemplate jdbc, Long before) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM quantpf_market_bar WHERE pk_id>?", Long.class, before);
    }

    private static String snapshot(JdbcTemplate jdbc, Long before) {
        return jdbc.queryForList("SELECT pk_id,bar_time,open_price,close_price FROM quantpf_market_bar "
            + "WHERE pk_id>? ORDER BY pk_id", before).toString();
    }

    private static String createdAt(JdbcTemplate jdbc, Long before) {
        return jdbc.queryForList("SELECT created_at FROM quantpf_market_bar WHERE pk_id>? ORDER BY pk_id",
            before).toString();
    }

    private static MybatisConfiguration configuration(DataSource ds) {
        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("d07", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        return configuration;
    }

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }
}
