package com.quantpf.collector.adapter.shfe;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上期所日行情正式 parser：跨交易日、字段、空值、重复、异常。 */
class ShfeDailyParserTest {

    private static String fixture(String name) throws Exception {
        try (var in = ShfeDailyParserTest.class.getResourceAsStream("/fixtures/shfe/" + name)) {
            if (in == null) {
                throw new IllegalStateException("fixture missing: " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    @DisplayName("SHFE-1 跨交易日：12-17/12-18 日期正确，同合约不跨日去重")
    void crossTradingDay() throws Exception {
        var d17 = ShfeDailyParser.parse(fixture("daily-20261217.json"));
        var d18 = ShfeDailyParser.parse(fixture("daily-20261218.json"));

        assertEquals(LocalDate.of(2026, 12, 17), d17.tradeDate());
        assertEquals(LocalDate.of(2026, 12, 18), d18.tradeDate());
        assertEquals(2, d17.quotes().size());
        assertEquals(2, d18.quotes().size());
        assertEquals("cu_f", d17.quotes().get(0).productId());
        assertEquals("2701", d17.quotes().get(0).deliveryMonth());
        assertEquals("2701", d18.quotes().get(0).deliveryMonth());
        assertEquals(0, new BigDecimal("108688").compareTo(d17.quotes().get(0).volume()));
        assertEquals(0, new BigDecimal("70181").compareTo(d18.quotes().get(0).volume()));
        System.out.println("EVIDENCE-SHFE-1 DATE17=" + d17.tradeDate() + " DATE18=" + d18.tradeDate()
            + " ROWS=2/2 SAME_CONTRACT_KEPT=true");
    }

    @Test
    @DisplayName("SHFE-2 字段映射；空字符串/缺可选字段 -> null")
    void mapsFieldsAndNulls() throws Exception {
        var page = ShfeDailyParser.parse(fixture("daily-20261218.json"));
        var first = page.quotes().get(0);
        assertEquals("cu_f", first.productId());
        assertEquals("铜", first.productName());
        assertEquals("2701", first.deliveryMonth());
        assertEquals(0, new BigDecimal("93020").compareTo(first.openPrice()));
        assertEquals(0, new BigDecimal("93860").compareTo(first.highPrice()));
        assertEquals(0, new BigDecimal("92680").compareTo(first.lowPrice()));
        assertEquals(0, new BigDecimal("70181").compareTo(first.volume()));
        assertEquals(0, new BigDecimal("155877").compareTo(first.openInterest()));
        assertEquals(0, new BigDecimal("3269167.945").compareTo(first.turnover()));
        assertNull(first.closePrice());
        assertNull(first.settlementPrice());

        var optional = ShfeDailyParser.parse(fixture("daily-missing-optional.json")).quotes().get(0);
        assertNull(optional.closePrice());
        assertNull(optional.settlementPrice());
        assertNull(optional.openInterest());
        assertNull(optional.turnover());
        System.out.println("EVIDENCE-SHFE-2 CLOSE=null SETTLE=null OPTIONAL=null");
    }

    @Test
    @DisplayName("SHFE-3 同一天重复合约去重为 1；空数组为 0")
    void emptyAndDuplicate() throws Exception {
        assertEquals(0, ShfeDailyParser.parse(fixture("daily-empty.json")).quotes().size());
        assertEquals(1, ShfeDailyParser.parse(fixture("daily-duplicate.json")).quotes().size());
        System.out.println("EVIDENCE-SHFE-3 EMPTY=0 DUPLICATE=1");
    }

    @Test
    @DisplayName("SHFE-4 缺必填字段/非数组/非数字 -> IllegalArgumentException")
    void rejectsMalformed() throws Exception {
        var missing = assertThrows(IllegalArgumentException.class,
            () -> ShfeDailyParser.parse(fixture("daily-missing-required.json")));
        assertTrue(missing.getMessage().contains("PRODUCTID"), missing.getMessage());

        var badArray = assertThrows(IllegalArgumentException.class,
            () -> ShfeDailyParser.parse(fixture("daily-bad-array.json")));
        assertTrue(badArray.getMessage().contains("o_curinstrument"), badArray.getMessage());

        var badNumber = assertThrows(IllegalArgumentException.class,
            () -> ShfeDailyParser.parse(fixture("daily-bad-number.json")));
        assertTrue(badNumber.getMessage().contains("OPENPRICE"), badNumber.getMessage());

        assertThrows(IllegalArgumentException.class,
            () -> ShfeDailyParser.parse("{\"o_curinstrument\":[]}"));
        System.out.println("EVIDENCE-SHFE-4 MISSING=PRODUCTID ARRAY=bad NUMBER=OPENPRICE");
    }
}
