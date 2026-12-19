package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.EastmoneyKlineAdapter;
import com.quantpf.marketdata.collect.TencentKlineAdapter;
import com.quantpf.marketdata.collect.TencentProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 腾讯 fqkline 适配器单测（不联网）：字段位序（开/收/高/低）、复权键选择、
 * 未来行隔离、host 白名单、日期格式转换、停用快速失败。
 */
class TencentKlineAdapterTest {

    /** 实测样本形态：第 2 个元素是「收」、第 3 个是「高」，必须按位取值。 */
    private static final String QFQ_JSON = """
        {"code":0,"msg":"","data":{"sh600000":{
          "qfqday":[["2026-12-10","10.450","10.780","10.800","10.390","964157.000"],
                    ["2026-12-11","10.420","10.380","10.430","10.240","666009.000"]]}}}""";

    private static final String HFQ_JSON = """
        {"code":0,"msg":"","data":{"sh600000":{
          "hfqday":[["2026-12-10","140.446","143.276","143.500","139.931","964157.000"]]}}}""";

    private static final String PLAIN_JSON = """
        {"code":0,"msg":"","data":{"sh600000":{
          "day":[["2026-12-10","10.450","10.780","10.800","10.390","964157.000"]]}}}""";

    private TencentKlineAdapter adapter() {
        return new TencentKlineAdapter(new TencentProperties(), () -> LocalDate.of(2026, 12, 12));
    }

    @Test
    @DisplayName("前复权解析：按位取值，开=1 收=2 高=3 低=4 量=5")
    void parseQfqByPosition() {
        TencentKlineAdapter.ParsedTencent p = adapter().parse(QFQ_JSON, "sh600000", TencentKlineAdapter.Fq.QFQ);
        assertEquals(2, p.bars().size());
        EastmoneyKlineAdapter.CanonicalBar first = p.bars().get(0);
        assertEquals(LocalDate.parse("2026-12-10"), first.tradeDate());
        assertEquals(0, new BigDecimal("10.450").compareTo(first.open()), "开");
        assertEquals(0, new BigDecimal("10.780").compareTo(first.close()), "收（第2位）");
        assertEquals(0, new BigDecimal("10.800").compareTo(first.high()), "高（第3位）");
        assertEquals(0, new BigDecimal("10.390").compareTo(first.low()), "低（第4位）");
        assertEquals(0, new BigDecimal("964157").compareTo(first.volume()), "量（手）");
        assertNull(first.amount(), "腾讯不返回成交额");
        assertNull(first.turnoverRate());
    }

    @Test
    @DisplayName("后复权：取 hfqday 键，价格量级与不复权明显不同")
    void parseHfq() {
        TencentKlineAdapter.ParsedTencent p = adapter().parse(HFQ_JSON, "sh600000", TencentKlineAdapter.Fq.HFQ);
        assertEquals(1, p.bars().size());
        assertEquals(0, new BigDecimal("140.446").compareTo(p.bars().get(0).open()));
    }

    @Test
    @DisplayName("不复权：取 day 键")
    void parseNone() {
        TencentKlineAdapter.ParsedTencent p = adapter().parse(PLAIN_JSON, "sh600000", TencentKlineAdapter.Fq.NONE);
        assertEquals(1, p.bars().size());
        assertEquals(0, new BigDecimal("10.450").compareTo(p.bars().get(0).open()));
    }

    @Test
    @DisplayName("未来行隔离：日期晚于今天进 futureBars")
    void isolatesFutureBars() {
        String raw = """
            {"code":0,"data":{"sh600000":{"day":[
              ["2026-12-11","10.420","10.380","10.430","10.240","666009.000"],
              ["2026-12-15","10.500","10.600","10.700","10.400","100000.000"]]}}}""";
        TencentKlineAdapter.ParsedTencent p = adapter().parse(raw, "sh600000", TencentKlineAdapter.Fq.NONE);
        assertEquals(1, p.bars().size());
        assertEquals(1, p.futureBars().size());
        assertEquals(LocalDate.parse("2026-12-15"), p.futureBars().get(0).tradeDate());
    }

    @Test
    @DisplayName("无数据：明确报错而非静默空")
    void rejectsEmpty() {
        assertThrows(IllegalStateException.class,
            () -> adapter().parse("{\"code\":0,\"data\":{}}", "sh999999", TencentKlineAdapter.Fq.QFQ));
        assertThrows(IllegalStateException.class,
            () -> adapter().parse("", "sh600000", TencentKlineAdapter.Fq.QFQ));
    }

    @Test
    @DisplayName("URL 组装：param=symbol,day,beg,end,count,fq")
    void buildUrl() {
        String url = adapter().buildUrl("sh600000", "20261201", "20261212", 100,
            TencentKlineAdapter.Fq.QFQ);
        assertTrue(url.contains("param=sh600000,day,2026-12-01,2026-12-12,100,qfq"), url);
    }

    @Test
    @DisplayName("count 超上限被夹到 maxBarsPerRequest")
    void clampsCount() {
        TencentProperties p = new TencentProperties();
        p.setMaxBarsPerRequest(200);
        String url = new TencentKlineAdapter(p, () -> LocalDate.of(2026, 12, 12))
            .buildUrl("sh600000", "20261201", "20261212", 9999, TencentKlineAdapter.Fq.QFQ);
        assertTrue(url.contains(",200,qfq"), url);
    }

    @Test
    @DisplayName("host 白名单：非 gtimg 域名拒绝")
    void rejectsForeignHost() {
        TencentProperties p = new TencentProperties();
        p.setKlineUrl("https://evil.example.com/x");
        TencentKlineAdapter a = new TencentKlineAdapter(p, () -> LocalDate.of(2026, 12, 12));
        assertThrows(IllegalStateException.class,
            () -> a.buildUrl("sh600000", "20261201", "20261212", 10, TencentKlineAdapter.Fq.QFQ));
    }

    @Test
    @DisplayName("停用：fetch 快速失败")
    void fetchFailsWhenDisabled() {
        TencentProperties p = new TencentProperties();
        p.setEnabled(false);
        TencentKlineAdapter a = new TencentKlineAdapter(p, () -> LocalDate.of(2026, 12, 12));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> a.fetch("sh600000", "20261201", "20261212", 10, TencentKlineAdapter.Fq.QFQ));
        assertTrue(ex.getMessage().contains("未启用"));
    }

    @Test
    @DisplayName("adjust_flag 反查口径")
    void adjustFlagMapping() {
        assertEquals(TencentKlineAdapter.Fq.QFQ, TencentKlineAdapter.Fq.ofAdjustFlag("qfq"));
        assertEquals(TencentKlineAdapter.Fq.HFQ, TencentKlineAdapter.Fq.ofAdjustFlag("HFQ"));
        assertEquals(TencentKlineAdapter.Fq.NONE, TencentKlineAdapter.Fq.ofAdjustFlag("none"));
        assertEquals(TencentKlineAdapter.Fq.NONE, TencentKlineAdapter.Fq.ofAdjustFlag(null));
        assertEquals(TencentKlineAdapter.Fq.NONE, TencentKlineAdapter.Fq.ofAdjustFlag("乱填"));
    }

    @Test
    @DisplayName("日期转换：yyyyMMdd → yyyy-MM-dd，已是横线格式原样")
    void dateConversion() {
        assertEquals("2026-12-01", TencentKlineAdapter.toDash("20261201"));
        assertEquals("2026-12-01", TencentKlineAdapter.toDash("2026-12-01"));
        assertThrows(IllegalArgumentException.class, () -> TencentKlineAdapter.toDash("2026"));
    }
}
