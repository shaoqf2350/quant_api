package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.MybatisSqlSessionFactoryBuilder;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import org.apache.ibatis.mapping.Environment;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.transaction.jdbc.JdbcTransactionFactory;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * R7 验收补充：只用只读方式核对「实体写库 + QueryWrapper 等值查找」这条幂等前置链路。
 * 不改产品代码，仅证明 CollectorJob 的 selectOne 在真实驱动下能否命中同一条 bar。
 */
class AgentDataR7VerifyTest {

    private static DataSource ds() {
        String url = System.getenv("QPF_RESEARCH_ACCEPTANCE_JDBC");
        Assumptions.assumeTrue(url != null, "Opt-in isolated MySQL acceptance");
        return new DriverManagerDataSource(url, "root", "");
    }

    @Test
    @DisplayName("R7-3 实体写库 bar_time 精确落 UTC 字面量；QueryWrapper 等值可命中（幂等前置）")
    void barTimeExactAndLookup() {
        DataSource ds = ds();
        var jdbc = new JdbcTemplate(ds);
        Long instrument = jdbc.queryForObject("SELECT pk_id FROM quantpf_instrument WHERE status='ACTIVE' "
            + "AND CHAR_LENGTH(CAST(pk_id AS CHAR))=19 LIMIT 1", Long.class);
        Assumptions.assumeTrue(instrument != null, "无 instrument");
        long pk = new Snowflake(17, 9).nextId();
        LocalDateTime barTime = LocalDateTime.of(2029, 5, 6, 0, 0);

        var configuration = new MybatisConfiguration();
        configuration.setEnvironment(new Environment("r7", new JdbcTransactionFactory(), ds));
        configuration.addMapper(MarketBarMapper.class);
        try (SqlSession session = new MybatisSqlSessionFactoryBuilder().build(configuration).openSession()) {
            MarketBarMapper mapper = session.getMapper(MarketBarMapper.class);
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
            bar.setTurnoverRate(new BigDecimal("0.25"));
            bar.setAvailableAt(LocalDateTime.of(2029, 5, 6, 8, 0));
            bar.setAdjustFlag("none");
            bar.setSource("tushare");
            bar.setCreatedAt(LocalDateTime.of(2029, 5, 6, 8, 0));
            mapper.insert(bar);
            session.commit();

            String stored = jdbc.queryForObject(
                "SELECT DATE_FORMAT(bar_time,'%Y-%m-%d %H:%i:%s') FROM quantpf_market_bar WHERE pk_id=?",
                String.class, pk);
            String available = jdbc.queryForObject(
                "SELECT DATE_FORMAT(available_at,'%Y-%m-%d %H:%i:%s') FROM quantpf_market_bar WHERE pk_id=?",
                String.class, pk);

            MarketBar found = mapper.selectOne(new QueryWrapper<MarketBar>()
                .eq("instrument_id", instrument)
                .eq("timeframe", "DAY")
                .eq("bar_time", barTime));

            System.out.println("EVIDENCE-R7-3 STORED=" + stored + " AVAILABLE=" + available
                + " LOOKUP_HIT=" + (found != null) + " BAR_TIME_EQ=" + "2029-05-06 00:00:00".equals(stored));

            assertEquals("2029-05-06 00:00:00", stored, "bar_time 被时区漂移");
            assertEquals("2029-05-06 08:00:00", available, "available_at 被时区漂移");
            assertNotNull(found, "QueryWrapper 等值查不到刚写入的行 → CollectorJob 幂等失效（会撞唯一键）");
        } finally {
            jdbc.update("DELETE FROM quantpf_market_bar WHERE pk_id=?", pk);
        }
    }
}
