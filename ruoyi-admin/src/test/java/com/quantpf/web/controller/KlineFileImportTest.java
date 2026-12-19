package com.quantpf.web.controller;

import com.quantpf.marketdata.importdata.KlineFileImportService;
import com.quantpf.marketdata.importdata.KlineFileParser;
import com.quantpf.marketdata.importdata.KlineImportProperties;
import com.quantpf.marketdata.importdata.KlineImportRow;
import com.quantpf.marketdata.importdata.KlineImportTemplate;
import org.apache.fesod.sheet.FastExcel;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P10 文件导入单元测试（纯函数，不起 Spring 上下文、不连数据库）。
 *
 * <p>覆盖用户指定的 12 项：CSV 正常/缺列/引号/BOM/日期三格式、JSON 数组与 JSONL、
 * XLSX、超行数截断、拒绝压缩包与含宏格式、四价非法、缺 sourceCode、sha256 不匹配。</p>
 *
 * <p>为什么不起 Spring：解析与校验都是无状态纯逻辑，用真实对象即可，
 * 启动上下文只会让测试变慢且掩盖问题。Service 的两条异常分支用 null mapper 验证——
 * 它们在**触达数据库之前**就必须抛出，若抛不出来就说明校验顺序错了。</p>
 */
@DisplayName("P10 文件导入")
class KlineFileImportTest {

    /** 标准表头（与 KlineImportTemplate.HEADER_SAMPLE 一致）。 */
    private static final String HEADER =
        "instrument_code,trade_date,open,high,low,close,volume,turnover,open_interest,settlement_price";

    private final KlineFileParser parser = new KlineFileParser();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // ---------------------------------------------------------------- 1. CSV 正常

    @Test
    @DisplayName("1. CSV 正常解析：字段映射正确，成交额按原值（万元）保留")
    void csvNormal() {
        String csv = HEADER + "\n"
            + "600000,2024-01-02,10.0000,10.5000,9.8000,10.2000,1000,12345.6,,\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);

        assertEquals(1, r.rows().size(), "应解析出 1 行");
        assertFalse(r.truncated(), "不应截断");
        KlineImportRow row = r.rows().get(0);
        assertTrue(row.valid(), "行应合法，实际错误：" + row.error());
        assertEquals("600000", row.instrumentCode());
        assertEquals(LocalDate.of(2024, 1, 2), row.tradeDate());
        assertEquals(0, new BigDecimal("10.2").compareTo(row.close()));
        assertEquals(0, new BigDecimal("1000").compareTo(row.volume()));
        // 关键：成交额不做换算（全系统统一万元）
        assertEquals(0, new BigDecimal("12345.6").compareTo(row.turnover()));
        assertNull(row.openInterest(), "空列应为 null 而非 0");
        assertNull(row.settlementPrice());
    }

    @Test
    @DisplayName("1b. 列顺序打乱也能按列名取值")
    void csvColumnOrderIndependent() {
        String csv = "trade_date,close,instrument_code,open,high,low\n"
            + "2024-01-02,10.2,600000,10.0,10.5,9.8\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);
        assertEquals(1, r.rows().size());
        assertEquals("600000", r.rows().get(0).instrumentCode());
        assertEquals(0, new BigDecimal("10.2").compareTo(r.rows().get(0).close()));
    }

    // --------------------------------------------------------- 2. 缺必填列报错

    @Test
    @DisplayName("2. 缺必填列 → IllegalArgumentException，消息里指明缺哪列")
    void missingRequiredColumn() {
        String csv = "instrument_code,trade_date,open,high,low\n"
            + "600000,2024-01-02,1,2,3\n";
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
            () -> parser.parse(bytes(csv), "csv", "UTF-8", null, 100));
        assertTrue(ex.getMessage().contains("close"), "应提示缺少 close，实际：" + ex.getMessage());
    }

    // ------------------------------------------------------- 3. 引号内含分隔符

    @Test
    @DisplayName("3. 引号内含逗号/千分位 → 仍解析为单列")
    void quotedFieldWithComma() {
        String csv = HEADER + "\n"
            + "\"600000\",\"2024-01-02\",\"10.0\",\"10.5\",\"9.8\",\"10.2\",\"1,000\",\"12,345.6\",,\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);
        assertEquals(1, r.rows().size());
        KlineImportRow row = r.rows().get(0);
        assertTrue(row.valid(), "行应合法，实际：" + row.error());
        // 千分位被容忍：1,000 → 1000
        assertEquals(0, new BigDecimal("1000").compareTo(row.volume()));
        assertEquals(0, new BigDecimal("12345.6").compareTo(row.turnover()));
    }

    // ------------------------------------------------------------ 4. UTF-8 BOM

    @Test
    @DisplayName("4. 表头带 UTF-8 BOM → 仍能匹配列名")
    void utf8Bom() {
        String csv = "\uFEFF" + HEADER + "\n"
            + "600000,2024-01-02,10.0,10.5,9.8,10.2,,,\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);
        assertEquals(1, r.rows().size(), "BOM 不应导致列名失配");
        assertTrue(r.rows().get(0).valid(), "实际：" + r.rows().get(0).error());
    }

    // ------------------------------------------------------- 5. 日期三种写法

    @Test
    @DisplayName("5. 日期三种写法都能解析：yyyy-MM-dd / yyyyMMdd / yyyy/MM/dd")
    void dateFormats() {
        String csv = HEADER + "\n"
            + "600000,2024-01-02,10.0,10.5,9.8,10.2,,,\n"
            + "600001,20240103,10.0,10.5,9.8,10.2,,,\n"
            + "600002,2024/01/04,10.0,10.5,9.8,10.2,,,\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);
        assertEquals(3, r.rows().size());
        assertEquals(LocalDate.of(2024, 1, 2), r.rows().get(0).tradeDate());
        assertEquals(LocalDate.of(2024, 1, 3), r.rows().get(1).tradeDate());
        assertEquals(LocalDate.of(2024, 1, 4), r.rows().get(2).tradeDate());
    }

    // ------------------------------------------------------------ 6. JSON / JSONL

    @Test
    @DisplayName("6a. JSON 对象数组解析")
    void jsonArray() {
        String json = "[{\"instrument_code\":\"600000\",\"trade_date\":\"2024-01-02\","
            + "\"open\":10.0,\"high\":10.5,\"low\":9.8,\"close\":10.2,\"turnover\":12345.6}]";
        KlineFileParser.ParseResult r = parser.parse(bytes(json), "json", "UTF-8", null, 100);
        assertEquals(1, r.rows().size());
        KlineImportRow row = r.rows().get(0);
        assertTrue(row.valid(), "实际：" + row.error());
        assertEquals("600000", row.instrumentCode());
        assertEquals(0, new BigDecimal("12345.6").compareTo(row.turnover()));
    }

    @Test
    @DisplayName("6b. JSONL 逐行解析")
    void jsonLines() {
        String jsonl = "{\"instrument_code\":\"600000\",\"trade_date\":\"2024-01-02\","
            + "\"open\":10.0,\"high\":10.5,\"low\":9.8,\"close\":10.2}\n"
            + "{\"instrument_code\":\"600001\",\"trade_date\":\"2024-01-03\","
            + "\"open\":11.0,\"high\":11.5,\"low\":10.8,\"close\":11.2}\n";
        KlineFileParser.ParseResult r = parser.parse(bytes(jsonl), "jsonl", "UTF-8", null, 100);
        assertEquals(2, r.rows().size());
        assertTrue(r.rows().get(0).valid(), "实际：" + r.rows().get(0).error());
        assertTrue(r.rows().get(1).valid(), "实际：" + r.rows().get(1).error());
        assertEquals("600001", r.rows().get(1).instrumentCode());
    }

    // ------------------------------------------------------------------ 7. XLSX

    @Test
    @DisplayName("7. XLSX 读取：首行表头被正确识别（回归 headRowNumber 缺陷）")
    void xlsxRead() throws Exception {
        List<List<String>> rows = new ArrayList<>();
        rows.add(List.of("instrument_code", "trade_date", "open", "high", "low", "close",
            "volume", "turnover", "open_interest", "settlement_price"));
        rows.add(List.of("600000", "2024-01-02", "10.0", "10.5", "9.8", "10.2", "1000", "12345.6", "", ""));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        FastExcel.write(out).head(headOf(rows.get(0))).sheet("kline").doWrite(List.of(rows.get(1)));

        KlineFileParser.ParseResult r = parser.parse(out.toByteArray(), "xlsx", "UTF-8", null, 100);
        assertEquals(1, r.rows().size(), "应解析出 1 条数据行（表头不算数据）");
        KlineImportRow row = r.rows().get(0);
        assertTrue(row.valid(), "行应合法，实际：" + row.error());
        assertEquals("600000", row.instrumentCode());
        assertEquals(LocalDate.of(2024, 1, 2), row.tradeDate());
        assertEquals(0, new BigDecimal("12345.6").compareTo(row.turnover()));
    }

    /** 把一行字符串转成 fesod 写入所需的 head 结构（每列一个 List.of(列名)）。 */
    private static List<List<String>> headOf(List<String> columns) {
        List<List<String>> head = new ArrayList<>();
        for (String c : columns) {
            head.add(List.of(c));
        }
        return head;
    }

    // --------------------------------------------------------- 8. 超行数截断

    @Test
    @DisplayName("8. 超 maxRows → truncated=true，且只读入上限条数")
    void truncated() {
        StringBuilder csv = new StringBuilder(HEADER).append('\n');
        for (int i = 0; i < 10; i++) {
            csv.append("60000").append(i).append(",2024-01-02,10.0,10.5,9.8,10.2,,,\n");
        }
        KlineFileParser.ParseResult r = parser.parse(bytes(csv.toString()), "csv", "UTF-8", null, 5);
        assertEquals(5, r.rows().size(), "只应读入 5 行");
        assertTrue(r.truncated(), "应标记截断");
    }

    // ----------------------------------------------- 9. 拒绝压缩包与含宏格式

    @Test
    @DisplayName("9. zip/rar/7z/xlsm/xls 一律拒绝，且给出原因")
    void blockedExtensions() {
        for (String ext : List.of("zip", "rar", "7z", "xlsm", "xls")) {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> KlineImportTemplate.resolveExtension("data." + ext), "应拒绝 ." + ext);
            assertNotNull(ex.getMessage());
            assertTrue(ex.getMessage().contains(ext), "消息应含扩展名 ." + ext + "，实际：" + ex.getMessage());
        }
        // 合法格式不应抛
        for (String ext : List.of("csv", "json", "jsonl", "txt", "xlsx")) {
            assertEquals(ext, KlineImportTemplate.resolveExtension("data." + ext));
        }
        // 无扩展名应拒绝
        assertThrows(IllegalArgumentException.class, () -> KlineImportTemplate.resolveExtension("nodot"));
    }

    // ----------------------------------------------------- 10. 四价非法逐行报错

    @Test
    @DisplayName("10. 四价非法：high<low、价格<=0 → 该行 valid()=false 且带原因，不中断整批")
    void invalidOhlc() {
        String csv = HEADER + "\n"
            + "600000,2024-01-02,10.0,9.0,9.5,10.2,,,\n"      // high < low
            + "600001,2024-01-02,0,10.5,9.8,10.2,,,\n"        // 价格为 0
            + "600002,2024-01-02,10.0,10.5,9.8,10.2,,,\n";    // 合法
        KlineFileParser.ParseResult r = parser.parse(bytes(csv), "csv", "UTF-8", null, 100);
        assertEquals(3, r.rows().size(), "非法行也要保留在报告里，不能静默丢弃");
        assertFalse(r.rows().get(0).valid(), "high<low 应判非法");
        assertNotNull(r.rows().get(0).error());
        assertFalse(r.rows().get(1).valid(), "价格为 0 应判非法");
        assertTrue(r.rows().get(2).valid(), "第 3 行应合法，实际：" + r.rows().get(2).error());
        assertEquals(2, r.invalidCount(), "应有 2 行非法");
        assertEquals(1, r.validCount());
    }

    // ------------------------------------------- 11/12. Service 前置校验（不碰库）

    @Test
    @DisplayName("11. 缺 sourceCode → ServiceException（在触达数据库之前）")
    void missingSourceCode() {
        KlineImportProperties props = new KlineImportProperties();
        // mapper 与 snowflake 传 null：若校验顺序正确，永远走不到它们
        KlineFileImportService svc = new KlineFileImportService(props, parser, null, null, null);
        String csv = HEADER + "\n600000,2024-01-02,10.0,10.5,9.8,10.2,,,\n";
        KlineFileImportService.Command cmd =
            new KlineFileImportService.Command(null, "DAY", "none", null, "UTF-8", null, true, null);
        ServiceException ex = assertThrows(ServiceException.class,
            () -> svc.importFile(cmd, bytes(csv), "a.csv"));
        assertTrue(ex.getMessage().contains("sourceCode") || ex.getMessage().contains("来源"),
            "应提示缺少来源编码，实际：" + ex.getMessage());
    }

    @Test
    @DisplayName("12. dryRun=false 且 sha256 不匹配 → ServiceException（不写库）")
    void sha256Mismatch() {
        KlineImportProperties props = new KlineImportProperties();
        assertTrue(props.isRequireDryRun(), "默认必须为 true，这是安全前提");
        KlineFileImportService svc = new KlineFileImportService(props, parser, null, null, null);
        String csv = HEADER + "\n600000,2024-01-02,10.0,10.5,9.8,10.2,,,\n";
        KlineFileImportService.Command cmd = new KlineFileImportService.Command(
            "TEST", "DAY", "none", null, "UTF-8", null, false, "deadbeefdeadbeef");
        ServiceException ex = assertThrows(ServiceException.class,
            () -> svc.importFile(cmd, bytes(csv), "a.csv"));
        assertTrue(ex.getMessage().contains("sha256") || ex.getMessage().contains("dry-run"),
            "应提示 sha256 不一致，实际：" + ex.getMessage());
    }

    @Test
    @DisplayName("12b. 提交时未带 expectSha256 → 拒绝（必须先 dry-run）")
    void missingExpectSha() {
        KlineImportProperties props = new KlineImportProperties();
        KlineFileImportService svc = new KlineFileImportService(props, parser, null, null, null);
        String csv = HEADER + "\n600000,2024-01-02,10.0,10.5,9.8,10.2,,,\n";
        KlineFileImportService.Command cmd = new KlineFileImportService.Command(
            "TEST", "DAY", "none", null, "UTF-8", null, false, null);
        ServiceException ex = assertThrows(ServiceException.class,
            () -> svc.importFile(cmd, bytes(csv), "a.csv"));
        assertTrue(ex.getMessage().contains("dry-run"), "应提示先 dry-run，实际：" + ex.getMessage());
    }
}
