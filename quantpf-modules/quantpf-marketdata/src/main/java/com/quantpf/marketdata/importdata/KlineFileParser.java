package com.quantpf.marketdata.importdata;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import org.apache.fesod.sheet.FastExcel;
import org.apache.fesod.sheet.context.AnalysisContext;
import org.apache.fesod.sheet.event.AnalysisEventListener;
import org.apache.fesod.sheet.support.ExcelTypeEnum;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 行情文件解析器（P10）：把 CSV / JSON / JSONL / XLSX 解析成 {@link KlineImportRow} 列表。
 *
 * <p><b>职责边界</b>：本类**只解析、不落库、不访问数据库**，因此可完全离线单测；
 * 归档、元数据校验、幂等入库全部在 {@link KlineFileImportService}。</p>
 *
 * <p><b>安全约束（逐条落地，不放宽）</b>：</p>
 * <ul>
 *   <li>不执行任何宏/脚本：XLSX 仅读取第一个工作表的单元格值；</li>
 *   <li>不接受压缩包（在 {@link KlineImportTemplate#resolveExtension} 处直接拒绝）；</li>
 *   <li>行数上限由调用方传入（{@code maxRows}），超限即停止解析并标记截断，
 *       不静默丢弃；</li>
 *   <li>任何一行解析异常都**不中断整批**，而是写进该行的 {@code error}，
 *       让使用者在 dry-run 报告里逐行看到原因。</li>
 * </ul>
 */
@Component
public class KlineFileParser {

    private static final Logger LOG = LoggerFactory.getLogger(KlineFileParser.class);

    /** 交易日支持的三种写法（按顺序尝试）。 */
    private static final List<DateTimeFormatter> DATE_FORMATS = List.of(
        DateTimeFormatter.ofPattern("yyyy-MM-dd"),
        DateTimeFormatter.ofPattern("yyyyMMdd"),
        DateTimeFormatter.ofPattern("yyyy/MM/dd"));

    /** Jackson 3（tools.jackson）构建器；与本仓 SinaKlineAdapter 保持同一套 JSON 栈。 */
    private final JsonMapper json = JsonMapper.builder().build();

    /**
     * 解析结果。
     *
     * @param rows     解析出的数据行（含非法行，非法行带 {@code error}）
     * @param headers  实际读到的表头（CSV/XLSX）；JSON 为空
     * @param truncated 是否因超出行数上限被截断
     */
    public record ParseResult(List<KlineImportRow> rows, List<String> headers, boolean truncated) {

        /** 合法行数。 */
        public long validCount() {
            return rows.stream().filter(KlineImportRow::valid).count();
        }

        /** 非法行数。 */
        public long invalidCount() {
            return rows.stream().filter(r -> !r.valid()).count();
        }
    }

    /**
     * 按扩展名分派解析。
     *
     * @param bytes    文件内容
     * @param ext      扩展名（小写，见 {@link KlineImportTemplate#resolveExtension}）
     * @param encoding 字符编码（仅 CSV/JSON 生效）
     * @param delimiter CSV 分隔符（仅 CSV 生效；支持自动识别）
     * @param maxRows  行数上限
     */
    public ParseResult parse(byte[] bytes, String ext, String encoding, String delimiter, int maxRows) {
        Objects.requireNonNull(bytes, "文件内容不能为空");
        Charset cs = resolveCharset(encoding);
        if (KlineImportTemplate.isExcel(ext)) {
            return parseExcel(bytes, maxRows);
        }
        if (KlineImportTemplate.isJson(ext)) {
            return parseJson(new String(bytes, cs), "jsonl".equals(ext), maxRows);
        }
        return parseCsv(new String(bytes, cs), delimiter, maxRows);
    }

    /** 编码白名单校验：只允许 UTF-8 / GBK（与 {@link KlineImportProperties#getAllowedEncodings()} 对齐）。 */
    private static Charset resolveCharset(String encoding) {
        String enc = encoding == null || encoding.isBlank() ? "UTF-8" : encoding.trim();
        if (!"UTF-8".equalsIgnoreCase(enc) && !"GBK".equalsIgnoreCase(enc)) {
            throw new IllegalArgumentException("不支持的字符编码 " + enc + "（仅 UTF-8 / GBK）");
        }
        return Charset.forName(enc);
    }

    // ------------------------------------------------------------------ CSV

    /**
     * 解析 CSV：首行为表头，按列名取值（对列顺序不敏感）。
     *
     * <p>分隔符自动识别：逗号 / 制表符 / 分号中取「表头行里出现次数最多」的那个；
     * 调用方显式指定时以指定值为准。</p>
     */
    ParseResult parseCsv(String text, String delimiter, int maxRows) {
        List<String> lines = splitCsvRecords(text, delimiter);
        if (lines.isEmpty()) {
            return new ParseResult(List.of(), List.of(), false);
        }
        char delim = resolveDelimiter(lines.get(0), delimiter);
        List<String> headerCells = splitCsvLine(lines.get(0), delim);
        List<String> headers = headerCells.stream().map(KlineImportTemplate::normalizeColumn).toList();
        List<String> missing = KlineImportTemplate.missingRequiredColumns(headers);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("表头缺少必填列 " + missing
                + "；模板样例表头为：" + KlineImportTemplate.HEADER_SAMPLE);
        }
        List<KlineImportRow> rows = new ArrayList<>();
        boolean truncated = false;
        for (int i = 1; i < lines.size(); i++) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            int lineNo = i + 1;
            List<String> cells = splitCsvLine(lines.get(i), delim);
            if (cells.stream().allMatch(c -> c == null || c.isBlank())) {
                continue;
            }
            Map<String, String> v = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                v.put(headers.get(c), c < cells.size() ? cells.get(c) : null);
            }
            rows.add(toRow(lineNo, v));
        }
        return new ParseResult(rows, headers, truncated);
    }

    /** 按引号规则（RFC4180 子集）切分记录，支持字段内换行的双引号包裹。 */
    static List<String> splitCsvRecords(String text, String delimiter) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        // 去掉 UTF-8 BOM，否则首列表头会带 U+FEFF 导致匹配失败
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < text.length() && text.charAt(i + 1) == '"') {
                    // "" 转义：原样保留两个引号，交给第二轮（splitCsvLine）还原成一个
                    cur.append('"').append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                    // 关键：**保留引号字符**。此前这里丢掉引号，导致 `"1,000"` 在第一轮就变成
                    // `1,000`，第二轮再按逗号切开成 `1` 和 `000` 两列——写单测时发现的真实缺陷
                    // （2026-12-13，KlineFileImportTest#quotedFieldWithComma 复现）。
                    cur.append(ch);
                }
            } else if (!inQuotes && (ch == '\n' || ch == '\r')) {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                out.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        if (cur.length() > 0) {
            out.add(cur.toString());
        }
        return out;
    }

    static char resolveDelimiter(String headerLine, String configured) {
        if (configured != null && !configured.isBlank()) {
            return configured.charAt(0);
        }
        int comma = count(headerLine, ',');
        int tab = count(headerLine, '\t');
        int semi = count(headerLine, ';');
        if (tab >= comma && tab >= semi && tab > 0) {
            return '\t';
        }
        if (semi > comma) {
            return ';';
        }
        return ',';
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    /** 切分单行（受引号保护）。 */
    static List<String> splitCsvLine(String line, char delim) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == '"') {
                if (inQuotes && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuotes = !inQuotes;
                }
            } else if (!inQuotes && ch == delim) {
                out.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(ch);
            }
        }
        out.add(cur.toString().trim());
        return out;
    }

    // ----------------------------------------------------------------- JSON

    /**
     * 解析 JSON：既支持「对象数组」也支持 JSON Lines（每行一个对象）。
     *
     * <p>字段名与 CSV 列名一致（大小写不敏感）；缺少必填字段按行报错。</p>
     */
    ParseResult parseJson(String text, boolean jsonLines, int maxRows) {
        List<JsonNode> nodes = new ArrayList<>();
        try {
            String trimmed = text == null ? "" : text.trim();
            if (trimmed.startsWith("[")) {
                for (JsonNode n : json.readTree(trimmed)) {
                    nodes.add(n);
                }
            } else {
                int lineNo = 0;
                for (String rawLine : text.split("\\r?\\n")) {
                    lineNo++;
                    String line = rawLine.trim();
                    if (line.isEmpty()) {
                        continue;
                    }
                    try {
                        nodes.add(json.readTree(line));
                    } catch (Exception ex) {
                        throw new IllegalArgumentException("第 " + lineNo + " 行不是合法 JSON：" + ex.getMessage());
                    }
                }
            }
        } catch (IllegalArgumentException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalArgumentException("JSON 解析失败：" + ex.getMessage());
        }
        List<KlineImportRow> rows = new ArrayList<>();
        boolean truncated = false;
        for (int i = 0; i < nodes.size(); i++) {
            if (rows.size() >= maxRows) {
                truncated = true;
                break;
            }
            JsonNode n = nodes.get(i);
            Map<String, String> v = new LinkedHashMap<>();
            // Jackson 3 用 properties()（Jackson 2 的 fieldNames() 已不存在）
            for (Map.Entry<String, JsonNode> e : n.properties()) {
                JsonNode val = e.getValue();
                v.put(KlineImportTemplate.normalizeColumn(e.getKey()),
                    val == null || val.isNull() ? null : val.asText());
            }
            rows.add(toRow(i + 1, v));
        }
        return new ParseResult(rows, List.of(), truncated);
    }

    // ---------------------------------------------------------------- XLSX

    /**
     * 解析 XLSX：只读第一个工作表，首行为表头。
     *
     * <p>用 fesod（EasyExcel 后继）的事件式读取，不会把整表载入内存；
     * 行数到达上限即抛异常终止，由本方法捕获并标记截断——**不静默截断**。</p>
     */
    ParseResult parseExcel(byte[] bytes, int maxRows) {
        List<List<String>> table = new ArrayList<>();
        boolean[] truncated = {false};
        try (ByteArrayInputStream in = new ByteArrayInputStream(bytes)) {
            FastExcel.read(in, new AnalysisEventListener<Map<Integer, String>>() {
                @Override
                public void invoke(Map<Integer, String> data, AnalysisContext context) {
                    if (table.size() >= maxRows + 1) {
                        truncated[0] = true;
                        throw new IllegalStateException("EXCEL_ROW_LIMIT");
                    }
                    int maxIdx = data.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1);
                    List<String> cells = new ArrayList<>();
                    for (int i = 0; i <= maxIdx; i++) {
                        cells.add(data.get(i));
                    }
                    table.add(cells);
                }

                @Override
                public void doAfterAllAnalysed(AnalysisContext context) {
                    // 无需收尾动作（数据已在 invoke 内收集）
                }
            })
                // headRowNumber(0)：把表头行也交给监听器。
                // fesod/EasyExcel 默认 headRowNumber=1 会把首行当表头吞掉，导致
                // 本方法下面 table.get(0) 取到的是第一条数据、列名全部错位——
                // 这是写单测时发现的真实缺陷（2026-12-13 修复）。
                .headRowNumber(0)
                .excelType(ExcelTypeEnum.XLSX).sheet(0).doRead();
        } catch (IllegalStateException ex) {
            if (!"EXCEL_ROW_LIMIT".equals(ex.getMessage())) {
                throw new IllegalArgumentException("XLSX 解析失败：" + ex.getMessage(), ex);
            }
        } catch (Exception ex) {
            throw new IllegalArgumentException("XLSX 解析失败（请确认是 .xlsx，不是改了后缀的 .xls/.xlsm）："
                + ex.getMessage(), ex);
        }
        if (table.isEmpty()) {
            return new ParseResult(List.of(), List.of(), truncated[0]);
        }
        List<String> headers = table.get(0).stream().map(KlineImportTemplate::normalizeColumn).toList();
        List<String> missing = KlineImportTemplate.missingRequiredColumns(headers);
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("表头缺少必填列 " + missing
                + "；模板样例表头为：" + KlineImportTemplate.HEADER_SAMPLE);
        }
        List<KlineImportRow> rows = new ArrayList<>();
        for (int i = 1; i < table.size(); i++) {
            List<String> cells = table.get(i);
            if (cells.stream().allMatch(c -> c == null || c.isBlank())) {
                continue;
            }
            Map<String, String> v = new LinkedHashMap<>();
            for (int c = 0; c < headers.size(); c++) {
                v.put(headers.get(c), c < cells.size() ? cells.get(c) : null);
            }
            rows.add(toRow(i + 1, v));
        }
        LOG.debug("XLSX 解析完成 行数={} 截断={}", rows.size(), truncated[0]);
        return new ParseResult(rows, headers, truncated[0]);
    }

    // --------------------------------------------------------------- 行装配

    /**
     * 把「列名 → 字符串」装配成 {@link KlineImportRow}。
     *
     * <p>数值解析失败**不中断整批**，而是写进该行 error 并保留 null 值，
     * 让报告能指明「第 N 行 turnover 不是数字」。</p>
     */
    KlineImportRow toRow(int lineNo, Map<String, String> v) {
        String code = trimToNull(v.get("instrument_code"));
        String dateRaw = trimToNull(v.get("trade_date"));
        LocalDate date = parseDate(dateRaw);
        StringBuilder err = new StringBuilder();
        BigDecimal open = parseDecimal(v.get("open"), "open", err);
        BigDecimal high = parseDecimal(v.get("high"), "high", err);
        BigDecimal low = parseDecimal(v.get("low"), "low", err);
        BigDecimal close = parseDecimal(v.get("close"), "close", err);
        BigDecimal volume = parseDecimal(v.get("volume"), "volume", err);
        BigDecimal turnover = parseDecimal(v.get("turnover"), "turnover", err);
        BigDecimal oi = parseDecimal(v.get("open_interest"), "open_interest", err);
        BigDecimal settle = parseDecimal(v.get("settlement_price"), "settlement_price", err);
        KlineImportRow row = new KlineImportRow(lineNo, code, date, open, high, low, close,
            volume, turnover, oi, settle, err.length() == 0 ? null : err.toString());
        String structural = row.validate();
        if (structural != null && row.valid()) {
            return row.withError(structural);
        }
        return row;
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** 交易日解析：支持 yyyy-MM-dd / yyyyMMdd / yyyy/MM/dd；空值返回 null。 */
    static LocalDate parseDate(String raw) {
        String v = trimToNull(raw);
        if (v == null) {
            return null;
        }
        // 干掉可能存在的 Excel 时间后缀，如 2024-01-02 00:00:00
        if (v.length() > 10 && v.indexOf(' ') > 0) {
            v = v.substring(0, v.indexOf(' ')).trim();
        }
        for (DateTimeFormatter f : DATE_FORMATS) {
            try {
                return LocalDate.parse(v, f);
            } catch (RuntimeException ignored) {
                // 继续尝试下一种格式
            }
        }
        return null;
    }

    private static BigDecimal parseDecimal(String raw, String column, StringBuilder err) {
        String v = trimToNull(raw);
        if (v == null) {
            return null;
        }
        // 容忍千分位逗号与中文全角空格（人工整理的文件经常带）
        String cleaned = v.replace(",", "").replace("\u00A0", "").replace(" ", "");
        try {
            return new BigDecimal(cleaned);
        } catch (NumberFormatException ex) {
            err.append(column).append(" 不是数字「").append(v).append("」；");
            return null;
        }
    }
}
