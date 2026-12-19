package com.quantpf.web.controller;

import com.quantpf.marketdata.collect.EastmoneyKlineAdapter;
import com.quantpf.marketdata.collect.SinaKlineAdapter;
import com.quantpf.marketdata.collect.SinaProperties;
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
 * 新浪日线适配器单测（不联网）：JSONP / A 股 JSON 解析、字段映射、未来行隔离、
 * 不支持代码（文华风格）拒绝、URL 组装与 host 白名单。
 */
class SinaKlineAdapterTest {

    /** 实测样本形态（截断）：期货 JSONP。 */
    private static final String FUT_JSONP = """
        /*<script>location.href='//sina.com';</script>*/
        var _x=([{"d":"2026-12-10","o":"3000.000","h":"3050.000","l":"2990.000","c":"3040.000","v":"1212122","p":"3649811","s":"3035.000"},
        {"d":"2026-12-11","o":"3040.000","h":"3060.000","l":"3030.000","c":"3050.000","v":"900000","p":"3600000","s":"3045.000"},
        {"d":"2026-12-14","o":"3050.000","h":"3070.000","l":"3040.000","c":"3060.000","v":"800000","p":"3550000","s":"3055.000"}])""";

    /** 实测样本形态（截断）：A 股 JSON。 */
    private static final String STOCK_JSON = """
        [{"day":"2026-12-10","open":"7.100","high":"7.160","low":"7.080","close":"7.130","volume":"20026161"},
        {"day":"2026-12-11","open":"7.130","high":"7.200","low":"7.100","close":"7.180","volume":"19305404"}]""";

    private SinaKlineAdapter adapter() {
        return new SinaKlineAdapter(new SinaProperties());
    }

    @Test
    @DisplayName("期货 JSONP 解析：d/o/h/l/c/v/p/s 正确映射，未来行隔离")
    void parseFuturesJsonp() {
        SinaKlineAdapter.ParsedSina p = adapter().parseFutures(FUT_JSONP, LocalDate.of(2026, 12, 12));
        assertEquals(2, p.bars().size(), "2026-12-14 为未来行");
        assertEquals(1, p.futureBars().size());
        assertEquals(LocalDate.of(2026, 12, 14), p.futureBars().get(0).tradeDate());

        EastmoneyKlineAdapter.CanonicalBar first = p.bars().get(0);
        assertEquals(LocalDate.of(2026, 12, 10), first.tradeDate());
        assertEquals(0, new BigDecimal("3000.000").compareTo(first.open()));
        assertEquals(0, new BigDecimal("3050.000").compareTo(first.high()));
        assertEquals(0, new BigDecimal("2990.000").compareTo(first.low()));
        assertEquals(0, new BigDecimal("3040.000").compareTo(first.close()));
        assertEquals(0, new BigDecimal("1212122").compareTo(first.volume()));
        assertNull(first.amount(), "新浪期货日线无成交额");
        assertEquals(0, new BigDecimal("3649811").compareTo(p.openInterest().get(0)));
    }

    @Test
    @DisplayName("期货不支持代码：返回 null 时明确报错（而非静默空）")
    void parseFuturesRejectsNullPayload() {
        String raw = "/*<script>location.href='//sina.com';</script>*/\nvar _x=(null);";
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> adapter().parseFutures(raw, LocalDate.of(2026, 12, 12)));
        assertTrue(ex.getMessage().contains("不支持该合约代码"));
    }

    @Test
    @DisplayName("A 股 JSON 解析：日线字段映射，无成交额/换手率")
    void parseStockJson() {
        SinaKlineAdapter.ParsedSina p = adapter().parseStock(STOCK_JSON, LocalDate.of(2026, 12, 12));
        assertEquals(2, p.bars().size());
        EastmoneyKlineAdapter.CanonicalBar first = p.bars().get(0);
        assertEquals(LocalDate.of(2026, 12, 10), first.tradeDate());
        assertEquals(0, new BigDecimal("7.100").compareTo(first.open()));
        assertEquals(0, new BigDecimal("7.130").compareTo(first.close()));
        assertEquals(0, new BigDecimal("20026161").compareTo(first.volume()), "新浪已是股");
        assertNull(first.amount());
        assertNull(first.turnoverRate());
        assertEquals(List.of(), p.openInterest());
    }

    @Test
    @DisplayName("A 股空响应/null：明确报错")
    void parseStockRejectsEmpty() {
        assertThrows(IllegalStateException.class, () -> adapter().parseStock("null", LocalDate.of(2026, 12, 12)));
        assertThrows(IllegalStateException.class, () -> adapter().parseStock("", LocalDate.of(2026, 12, 12)));
    }

    @Test
    @DisplayName("URL 组装：期货用 symbol，A 股带 scale/datalen")
    void buildUrl() {
        String fut = adapter().buildUrl(SinaKlineAdapter.Kind.FUTURE_DAILY, "RB0", "20261201", "20261212", 0);
        assertTrue(fut.contains("InnerFuturesNewService.getDailyKLine?symbol=RB0"));
        String stk = adapter().buildUrl(SinaKlineAdapter.Kind.STOCK_DAILY, "sh600000", "20261201", "20261212", 1023);
        assertTrue(stk.contains("symbol=sh600000&scale=240&ma=no&datalen=1023"));
    }

    @Test
    @DisplayName("host 白名单：非 sina 域名拒绝（防 SSRF/配置漂移）")
    void buildUrlRejectsForeignHost() {
        SinaProperties props = new SinaProperties();
        props.setFuturesDailyUrl("https://evil.example.com/x");
        SinaKlineAdapter a = new SinaKlineAdapter(props);
        assertThrows(IllegalStateException.class,
            () -> a.buildUrl(SinaKlineAdapter.Kind.FUTURE_DAILY, "RB0", "20261201", "20261212", 0));
    }

    @Test
    @DisplayName("enabled=false：fetch 直接失败，不发网络请求")
    void fetchFailsFastWhenDisabled() {
        SinaProperties props = new SinaProperties();
        props.setEnabled(false);
        SinaKlineAdapter a = new SinaKlineAdapter(props);
        IllegalStateException ex = assertThrows(IllegalStateException.class,
            () -> a.fetch(SinaKlineAdapter.Kind.FUTURE_DAILY, "RB0", "20261201", "20261212", 1023));
        assertTrue(ex.getMessage().contains("未启用"));
    }
}
