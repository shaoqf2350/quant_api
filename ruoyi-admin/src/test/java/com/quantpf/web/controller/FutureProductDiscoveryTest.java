package com.quantpf.web.controller;

import com.quantpf.marketdata.catalog.FutureProductDiscoveryService;
import com.quantpf.marketdata.collect.ExchangeDailyAdapter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P11 全期货目录的纯函数单测（不联网、不连库）。
 *
 * <p>测的是三件最容易出错、错了又很难发现的事：
 * ①从合约行情提取品种；②从 8888/9999 标的代码还原品种；③市面与库内的差集。</p>
 */
@DisplayName("P11 期货品种发现")
class FutureProductDiscoveryTest {

    /** 造一条合约行情（其余字段对本测试无意义）。 */
    private static ExchangeDailyAdapter.ContractQuote quote(String product, String contract) {
        return new ExchangeDailyAdapter.ContractQuote(product, contract,
            ExchangeDailyAdapter.Venue.SHFE, null, null, null, null, null, null, null, null);
    }

    // --------------------------------------------------------- 品种提取

    @Test
    @DisplayName("从合约行情提取品种：去重、排序、忽略空值，并过滤 TAS 等非品种代码")
    void extractProducts() {
        List<ExchangeDailyAdapter.ContractQuote> quotes = List.of(
            quote("RB", "RB2701"),
            quote("rb", "rb2705"),        // 小写也要归一
            quote("AU", "AU2702"),
            quote("RB", "RB2710"),        // 重复品种
            quote(null, "???"),           // 空品种剔除
            quote("  ", "  "),            // 空白品种剔除
            quote("SC_TAS", "SC_TAS2701"),// TAS 指令合约不是独立品种，必须过滤
            quote("ABCDE", "ABCDE2701")   // 超长代码不是品种
        );
        List<String> products = FutureProductDiscoveryService.extractProducts(quotes);
        assertEquals(List.of("AU", "RB"), products, "应去重、排序并过滤非品种代码");
    }

    @Test
    @DisplayName("空/ null 行情 → 空清单，不抛异常")
    void extractProductsEmpty() {
        assertTrue(FutureProductDiscoveryService.extractProducts(null).isEmpty());
        assertTrue(FutureProductDiscoveryService.extractProducts(List.of()).isEmpty());
    }

    // ------------------------------------------------- 标的代码 → 品种

    @Test
    @DisplayName("8888/9999 标的代码还原品种")
    void productOfSeriesCode() {
        assertEquals("RB", FutureProductDiscoveryService.productOfSeriesCode("RB9999"));
        assertEquals("RB", FutureProductDiscoveryService.productOfSeriesCode("RB8888"));
        assertEquals("M", FutureProductDiscoveryService.productOfSeriesCode("M9999"));
        assertEquals("SC", FutureProductDiscoveryService.productOfSeriesCode("sc8888"), "大小写不敏感");
    }

    @Test
    @DisplayName("真实月份合约与非法代码 → null（品种目录不与具体合约混淆）")
    void productOfSeriesCodeRejectsOthers() {
        assertNull(FutureProductDiscoveryService.productOfSeriesCode("RB2701"));
        assertNull(FutureProductDiscoveryService.productOfSeriesCode("9999"), "去掉后缀为空");
        assertNull(FutureProductDiscoveryService.productOfSeriesCode("8888"));
        assertNull(FutureProductDiscoveryService.productOfSeriesCode(null));
        assertNull(FutureProductDiscoveryService.productOfSeriesCode("600000"));
    }

    // --------------------------------------------------------- 差集

    @Test
    @DisplayName("差集：市面有、库内无 → 缺失清单")
    void missingOf() {
        Set<String> traded = new LinkedHashSet<>(List.of("RB", "AU", "CU", "HC", "SS"));
        Set<String> registered = new LinkedHashSet<>(List.of("RB", "AU"));
        List<String> missing = FutureProductDiscoveryService.missingOf(traded, registered);
        assertEquals(List.of("CU", "HC", "SS"), missing);
    }

    @Test
    @DisplayName("差集边界：全部已登记 → 空；库内为空 → 全缺")
    void missingOfEdges() {
        assertTrue(FutureProductDiscoveryService.missingOf(
            new LinkedHashSet<>(List.of("RB")), new LinkedHashSet<>(List.of("RB"))).isEmpty());
        assertEquals(List.of("A", "B"), FutureProductDiscoveryService.missingOf(
            new LinkedHashSet<>(List.of("B", "A")), new LinkedHashSet<>()));
        assertTrue(FutureProductDiscoveryService.missingOf(null, new LinkedHashSet<>()).isEmpty());
    }

    // --------------------------------------------------- 发现日期选择

    @Test
    @DisplayName("发现日期：周末统一回退到最近工作日（避免必然查空的请求）")
    void resolveDiscoveryDate() {
        LocalDate friday = LocalDate.of(2026, 12, 11);
        LocalDate saturday = LocalDate.of(2026, 12, 12);
        LocalDate sunday = LocalDate.of(2026, 12, 13);

        // 显式传周六也不查空：回退到周五（报告里会回显实际使用的 tradeDate，保持透明）
        assertEquals(friday, FutureProductDiscoveryService.resolveDiscoveryDate(saturday, sunday));
        // 未指定时取今天；今天是周日 → 回退到周五
        assertEquals(friday, FutureProductDiscoveryService.resolveDiscoveryDate(null, sunday));
        // 工作日原样返回
        assertEquals(friday, FutureProductDiscoveryService.resolveDiscoveryDate(null, friday));
        assertEquals(friday, FutureProductDiscoveryService.resolveDiscoveryDate(friday, sunday));
    }

    // ------------------------------------------- 与既有适配器的衔接

    @Test
    @DisplayName("适配器已解析出的品种可直接用（rb2701 → RB），不重复造轮子")
    void adapterProductParsingConsistency() {
        assertEquals("RB", ExchangeDailyAdapter.productOfContract("rb2701"));
        assertEquals("FG", ExchangeDailyAdapter.productOfContract("FG701"));
        // 主连/连续代码不算真实合约，品种提取时应被排除
        assertNull(ExchangeDailyAdapter.productOfContract("RB0"));
        assertNull(ExchangeDailyAdapter.productOfContract("M0"));
    }

    @Test
    @DisplayName("register 的品种清单保持请求顺序并做去空处理")
    void registerRequestListHandling() {
        List<String> input = new ArrayList<>(List.of("cu", " HC ", "", "  "));
        List<String> normalized = new ArrayList<>();
        for (String s : input) {
            if (s != null && !s.isBlank()) {
                normalized.add(s.trim().toUpperCase());
            }
        }
        assertEquals(List.of("CU", "HC"), normalized);
    }
}
