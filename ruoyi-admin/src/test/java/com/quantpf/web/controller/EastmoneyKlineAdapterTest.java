package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.EastmoneyKlineAdapter;
import com.quantpf.marketdata.collect.EastmoneyProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 东财 K 线适配器单测（不联网）：字段映射（用户 2026-12-12 实测样例口径）、
 * 未来行隔离（样例含晚于查询日的 2026-12-14）、URL 组装、结构异常拒绝。
 */
class EastmoneyKlineAdapterTest {

    /** 用户实测样例：17 根日线，末行 2026-12-14 晚于查询日 2026-12-12（数据源异常口径）。 */
    private static final String SAMPLE = """
        {"rc":0,"rt":17,"svr":177617936,"lt":1,"full":0,"dlmkts":"","dsc":"0","data":{"code":"rbm","market":113,
        "name":"螺纹钢主连","decimal":0,"dktotal":4317,"preKPrice":2983.0,"klines":[
        "2026-11-20,2990,2999,3032,2986,1212122,36498141184,1.54,0.54,16,0.00",
        "2026-11-23,3000,3004,3008,2980,724144,21685520128,0.93,-0.23,-7,0.00",
        "2026-11-24,3004,3028,3033,2997,892143,26900689408,1.20,1.14,34,0.00",
        "2026-11-25,3027,3062,3075,3014,1224301,37313473536,2.02,1.56,47,0.00",
        "2026-11-26,3065,3070,3072,3051,625419,19156948224,0.69,0.75,23,0.00",
        "2026-11-27,3075,3077,3093,3057,788157,24224713216,1.18,0.46,14,0.00",
        "2026-11-30,3077,3073,3088,3062,749572,23025417984,0.85,0.00,0,0.00",
        "2026-12-01,3071,3078,3082,3058,362706,11133326080,0.78,0.23,7,0.00",
        "2026-12-02,3051,3053,3061,3042,519355,15858050816,0.62,0.33,10,0.00",
        "2026-12-03,3053,3052,3064,3045,465618,14217604608,0.62,-0.03,-1,0.00",
        "2026-12-04,3050,3043,3072,3041,659179,20164377856,1.02,-0.33,-10,0.00",
        "2026-12-07,3043,3026,3047,3021,721559,21900721408,0.85,-1.08,-33,0.00",
        "2026-12-08,3026,3028,3034,3015,508910,15392986368,0.63,-0.23,-7,0.00",
        "2026-12-09,3028,3026,3032,3014,481416,14550021632,0.60,0.07,2,0.00",
        "2026-12-10,3023,2995,3026,2993,718481,21631014912,1.09,-0.89,-27,0.00",
        "2026-12-11,3000,2969,3001,2968,778967,23233515264,1.10,-1.36,-41,0.00",
        "2026-12-14,2970,2962,2973,2951,355936,10535141930,0.74,-0.67,-20,0.00"]}}
        """;

    private EastmoneyKlineAdapter adapterWithToday(LocalDate today) {
        EastmoneyProperties props = new EastmoneyProperties();
        return new EastmoneyKlineAdapter(props, () -> today);
    }

    @Test
    @DisplayName("解析用户实测样例：字段顺序 date,open,close,high,low,volume,amount,…,换手率")
    void parseMapsFieldsByUserSampleOrder() {
        EastmoneyKlineAdapter.ParsedKlines parsed = adapterWithToday(LocalDate.of(2026, 12, 12)).parse(SAMPLE);
        assertEquals(16, parsed.bars().size(), "16 根有效（2026-12-14 为未来行隔离）");
        assertEquals(1, parsed.futureBars().size());
        assertEquals(LocalDate.of(2026, 12, 14), parsed.futureBars().get(0).tradeDate());

        EastmoneyKlineAdapter.CanonicalBar first = parsed.bars().get(0);
        assertEquals(LocalDate.of(2026, 11, 20), first.tradeDate());
        assertEquals(new BigDecimal("2990"), first.open());
        assertEquals(new BigDecimal("2999"), first.close());
        assertEquals(new BigDecimal("3032"), first.high());
        assertEquals(new BigDecimal("2986"), first.low());
        assertEquals(new BigDecimal("1212122"), first.volume());
        assertEquals(new BigDecimal("36498141184"), first.amount());
        assertEquals(new BigDecimal("0.00"), first.turnoverRate());
    }

    @Test
    @DisplayName("klines 缺失/为空不报错，返回空列表（SOURCE_EMPTY 口径）")
    void parseHandlesEmptyKlines() {
        EastmoneyKlineAdapter.ParsedKlines parsed = adapterWithToday(LocalDate.of(2026, 12, 12))
            .parse("{\"rc\":0,\"data\":{\"code\":\"rbm\",\"klines\":[]}}");
        assertEquals(0, parsed.bars().size());
        assertEquals(0, parsed.futureBars().size());
    }

    @Test
    @DisplayName("data 节点缺失：视为接口结构变化，拒绝解析")
    void parseRejectsMissingDataNode() {
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> adapterWithToday(LocalDate.of(2026, 12, 12)).parse("{\"rc\":1,\"data\":null}"));
        assertTrue(ex.getMessage().contains("data"));
    }

    @Test
    @DisplayName("klines 行列数不足：拒绝并提示")
    void parseRejectsShortColumnRow() {
        String bad = "{\"rc\":0,\"data\":{\"klines\":[\"2026-12-01,10,11,12\"]}}";
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> adapterWithToday(LocalDate.of(2026, 12, 12)).parse(bad));
        assertTrue(ex.getMessage().contains("行列数不足"));
    }

    @Test
    @DisplayName("URL 组装：secid/klt/fqt/beg/end 按用户实测参数拼装")
    void buildKlineUrlMatchesUserSample() {
        String url = adapterWithToday(LocalDate.of(2026, 12, 12))
            .buildKlineUrl("113.rbm", EastmoneyKlineAdapter.Klt.DAY, 0, "20261120", "20500101");
        assertNotNull(url);
        assertTrue(url.startsWith("https://push2his.eastmoney.com/api/qt/stock/kline/get?secid=113.rbm"));
        assertTrue(url.contains("&klt=101&fqt=0&beg=20261120&end=20500101"));
        assertTrue(url.contains("fields2=f51,f52,f53,f54,f55,f56,f57,f58,f59,f60,f61"));
        String weekly = adapterWithToday(LocalDate.of(2026, 12, 12))
            .buildKlineUrl("113.rbm", EastmoneyKlineAdapter.Klt.WEEK, 0, "20261120", "20500101");
        assertTrue(weekly.contains("&klt=102"));
        String monthly = adapterWithToday(LocalDate.of(2026, 12, 12))
            .buildKlineUrl("113.rbm", EastmoneyKlineAdapter.Klt.MONTH, 0, "20261120", "20500101");
        assertTrue(monthly.contains("&klt=103"));
    }

    @Test
    @DisplayName("host 白名单：非 eastmoney.com 地址拒绝（防配置漂移/SSRF）")
    void buildKlineUrlRejectsForeignHost() {
        EastmoneyProperties props = new EastmoneyProperties();
        props.setKlineUrl("https://evil.example.com/api/qt/stock/kline/get");
        EastmoneyKlineAdapter adapter = new EastmoneyKlineAdapter(props, () -> LocalDate.of(2026, 12, 12));
        assertThrows(IllegalStateException.class,
            () -> adapter.buildKlineUrl("1.600000", EastmoneyKlineAdapter.Klt.DAY, 0, "20261201", "20261212"));
    }

    @Test
    @DisplayName("周期映射：DAY/WEEK/MONTH 可解析，未知周期拒绝")
    void kltMapping() {
        assertEquals("101", EastmoneyKlineAdapter.Klt.ofTimeframe("DAY").code());
        assertEquals("102", EastmoneyKlineAdapter.Klt.ofTimeframe("WEEK").code());
        assertEquals("103", EastmoneyKlineAdapter.Klt.ofTimeframe("MONTH").code());
        assertThrows(IllegalArgumentException.class, () -> EastmoneyKlineAdapter.Klt.ofTimeframe("MIN1"));
    }

    @Test
    @DisplayName("enabled=false 时 fetchKlines 直接失败，不发网络请求")
    void fetchFailsFastWhenDisabled() {
        EastmoneyProperties props = new EastmoneyProperties();
        props.setEnabled(false);
        EastmoneyKlineAdapter adapter = new EastmoneyKlineAdapter(props, () -> LocalDate.of(2026, 12, 12));
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> adapter.fetchKlines("1.600000", EastmoneyKlineAdapter.Klt.DAY, 0, "20261201", "20261212"));
        assertTrue(ex.getMessage().contains("未启用"));
    }

    @Test
    @DisplayName("成交量 '-' 与空值解析为 null（缺失不补 0）")
    void parseNullishVolumeAsNull() {
        String raw = "{\"rc\":0,\"data\":{\"klines\":[\"2026-12-01,10,11,12,9,-,1000,1,1,1,0.5\"]}}";
        List<EastmoneyKlineAdapter.CanonicalBar> bars =
            adapterWithToday(LocalDate.of(2026, 12, 12)).parse(raw).bars();
        assertEquals(1, bars.size());
        assertNull(bars.get(0).volume());
    }
}
