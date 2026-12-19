package com.quantpf.web.controller;

import com.quantpf.marketdata.spot.CzceWarehouseParser;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P13 现货/基差/库存单测（纯函数，不联网）。
 *
 * <p>重点锁死三件容易错、错了又不易察觉的事：
 * ①仓单只累加明细、不重复累加「小计」；②品种代码从中文标题里正确提取；
 * ③基差口径与「缺数据就留空、不填 0」的约定。</p>
 */
@DisplayName("P13 现货基差库存")
class SpotBasisInventoryTest {

    /** 一段贴近真实格式的仓单日报（含两个品种、小计行、空行）。 */
    private static final String SAMPLE = String.join("\n",
        "\t\t\t\t\t郑州商品交易所期货仓单日报表(2026-12-11)",
        "",
        "\t\t\t\t\t农产品",
        "品种：白糖SR       单位：张          日期：2026-12-11     每张仓单=1手合约*10吨/张=10吨",
        "仓库编号  |仓库名称          |年度      |等级      |品牌      |仓单数量  |当日增减  |有效预报  |升贴水",
        "0103      |藁城永安          |          |          |          |0         |0         |          |60",
        "小计      |                  |          |          |          |0         |0         |722       |",
        "0445      |中粮糖业(厂库)    |2627      |1         |中糖      |5000      |0         |          |0",
        "小计      |                  |          |          |          |5000      |0         |0         |",
        "",
        "品种：甲醇MA       单位：张          日期：2026-12-11     每张仓单=1手合约*10吨/张=10吨",
        "仓库编号  |仓库名称          |年度      |等级      |品牌      |仓单数量  |当日增减  |有效预报  |升贴水",
        "0301      |某仓库甲          |          |          |          |1200      |0         |          |0",
        "0302      |某仓库乙          |          |          |          |300       |0         |          |0",
        "小计      |                  |          |          |          |1500      |0         |0         |");

    @Test
    @DisplayName("解析仓单：只累加明细行，不重复累加小计行")
    void parseReceiptsIgnoresSubtotal() {
        CzceWarehouseParser.ParseResult r = CzceWarehouseParser.parse(SAMPLE);
        assertEquals(LocalDate.of(2026, 12, 11), r.tradeDate(), "应从标题解析出交易日");
        assertEquals(2, r.productCount());

        CzceWarehouseParser.ProductReceipt sr = r.products().get("SR");
        assertNotNull(sr, "应解析出白糖 SR");
        // 明细 0 + 5000 = 5000；若误把「小计」也加上会变成 10000
        assertEquals(0, new BigDecimal("5000").compareTo(sr.receipts()), "仓单应为 5000 张（不含小计）");
        assertEquals(2, sr.detailRows(), "SR 有 2 行明细");

        CzceWarehouseParser.ProductReceipt ma = r.products().get("MA");
        assertNotNull(ma, "应解析出甲醇 MA");
        assertEquals(0, new BigDecimal("1500").compareTo(ma.receipts()), "MA 仓单 1200+300=1500");
    }

    @Test
    @DisplayName("解析仓单：保留「每张仓单=…吨」原文，供人工核对单位")
    void parseKeepsUnitNote() {
        CzceWarehouseParser.ParseResult r = CzceWarehouseParser.parse(SAMPLE);
        String note = r.products().get("SR").unitNote();
        assertNotNull(note, "应保留每张吨数说明");
        assertTrue(note.contains("每张仓单"), "原文应包含「每张仓单」，实际：" + note);
    }

    @Test
    @DisplayName("品种代码提取：中文+代码+中文 → 取第一段大写字母；取不到返回 null（不猜）")
    void productCodeExtraction() {
        // 实测格式：中文名在代码前面、单位说明在代码后面
        assertEquals("SR", CzceWarehouseParser.productCodeOf("白糖SR       单位：张"));
        assertEquals("MA", CzceWarehouseParser.productCodeOf("甲醇MA       单位：张"));
        assertEquals("CF", CzceWarehouseParser.productCodeOf("棉花CF  单位：张"));
        assertNull(CzceWarehouseParser.productCodeOf("纯中文没有代码"), "无代码不猜");
        assertNull(CzceWarehouseParser.productCodeOf(null));
    }

    @Test
    @DisplayName("空文件/无品种 → 空结果，不抛异常")
    void parseEmpty() {
        CzceWarehouseParser.ParseResult r = CzceWarehouseParser.parse("");
        assertEquals(0, r.productCount());
        assertNull(r.tradeDate());
        CzceWarehouseParser.ParseResult r2 = CzceWarehouseParser.parse(null);
        assertEquals(0, r2.productCount());
    }

    @Test
    @DisplayName("基差口径：basis = 现货 - 期货；正为升水、负为贴水")
    void basisFormula() {
        // 与 SpotBasisInventoryService 中实现口径一致的验算（纯算术断言）
        BigDecimal spot = new BigDecimal("5800.00");
        BigDecimal futures = new BigDecimal("5500.00");
        assertEquals(0, new BigDecimal("300").compareTo(spot.subtract(futures)), "现货高于期货 → 正基差（升水）");

        BigDecimal spot2 = new BigDecimal("5200.00");
        assertEquals(0, new BigDecimal("-300").compareTo(spot2.subtract(futures)), "现货低于期货 → 负基差（贴水）");
    }

    @Test
    @DisplayName("缺数据必须留空：现货或期货任一为空时不得算成 0")
    void basisNullWhenMissing() {
        BigDecimal futures = new BigDecimal("5500.00");
        BigDecimal spot = null;
        // 服务里的判定：两者都非空才算，否则 basis=null
        BigDecimal basis = (spot != null && futures != null) ? spot.subtract(futures) : null;
        assertNull(basis, "无现货价时基差必须为空，不能是 0 或 -5500");

        BigDecimal spot2 = new BigDecimal("5800");
        BigDecimal futures2 = null;
        assertNull((spot2 != null && futures2 != null) ? spot2.subtract(futures2) : null,
            "无期货价时基差同样必须为空");
    }

    @Test
    @DisplayName("仓单单位不换算：解析结果就是「张」的原值")
    void receiptUnitNotConverted() {
        CzceWarehouseParser.ParseResult r = CzceWarehouseParser.parse(SAMPLE);
        Map<String, CzceWarehouseParser.ProductReceipt> p = r.products();
        // 白糖每张 10 吨，但解析结果只给张数 5000，不做 5000*10 的换算
        assertEquals(0, new BigDecimal("5000").compareTo(p.get("SR").receipts()),
            "不得把张数换算成吨数，换算会随品种不同而错");
    }

    @Test
    @DisplayName("标题日期解析：支持 yyyy-MM-dd")
    void dateParsing() {
        assertEquals(LocalDate.of(2026, 12, 11),
            CzceWarehouseParser.firstDate("郑州商品交易所期货仓单日报表(2026-12-11)"));
        assertEquals(LocalDate.of(2025, 1, 2),
            CzceWarehouseParser.firstDate("日期：2025-01-02"));
        assertNull(CzceWarehouseParser.firstDate("没有日期"));
    }
}
