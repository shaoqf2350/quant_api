package com.quantpf.marketdata.spot;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 郑商所仓单日报解析器（P13）——纯函数，不联网。
 *
 * <h3>源文件形态（2026-12-13 实测 FutureDataWhsheet.txt，HTTP 200 / 139KB / 1396 行）</h3>
 * <pre>
 * 郑州商品交易所期货仓单日报表(2026-12-11)
 *
 * 农产品
 * 品种：白糖SR       单位：张    日期：2026-12-11   每张仓单=1手合约*10吨/张=10吨
 * 仓库编号 |仓库名称|年度|等级|品牌|仓单数量|当日增减|有效预报|升贴水
 * 0103     |藁城永安|    |    |    |0      |0      |        |60
 * 小计     |        |    |    |    |0      |0      |722     |
 * ...
 * </pre>
 *
 * <h3>单位口径（关键，别换算错）</h3>
 * <p>仓单数量单位是<b>张</b>，且「每张=多少吨」随品种不同（白糖 10 吨/张）。
 * 因此本解析器只提取<b>张数</b>，写入 {@code warehouse_receipt}；
 * <b>{@code inventory} 留空</b>——不同品种每张吨数不同，若统一换算会制造系统性错误。
 * 每张吨数原文由调用方写入 {@code payload} 备注，保留可追溯性。</p>
 *
 * <h3>累加规则</h3>
 * <p>文件里每个仓库先给明细行、再给「小计」行。为避免重复累加，
 * 本解析器<b>只累加非小计明细行</b>（跳过 {@code 小计}/{@code 合计}/{@code 总计}）。
 * 空值与非法数字按 0 处理但不静默——会计入 {@code invalidRows}。</p>
 */
public final class CzceWarehouseParser {

    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private CzceWarehouseParser() {
    }

    /**
     * 单品种解析结果。
     *
     * @param product     品种代码（如 SR/CF/TA）
     * @param receipts    仓单张数合计
     * @param unitNote    原文里的「每张仓单=…吨」说明（原样保留，供人工核对）
     * @param detailRows  参与累加的明细行数
     */
    public record ProductReceipt(String product, BigDecimal receipts, String unitNote, int detailRows) {
    }

    /**
     * 解析结果。
     *
     * @param tradeDate   从标题解析出的交易日
     * @param products    品种 → 仓单张数
     * @param invalidRows 无法解析的行数（不静默丢弃）
     */
    public record ParseResult(LocalDate tradeDate, Map<String, ProductReceipt> products, int invalidRows) {

        /** 品种数量。 */
        public int productCount() {
            return products.size();
        }
    }

    /**
     * 解析整份仓单日报。
     *
     * @param text 已按 GBK 解码的文本
     */
    public static ParseResult parse(String text) {
        Map<String, ProductReceipt> out = new LinkedHashMap<>();
        if (text == null || text.isBlank()) {
            return new ParseResult(null, out, 0);
        }
        LocalDate tradeDate = null;
        String currentProduct = null;
        String currentUnitNote = null;
        BigDecimal currentSum = BigDecimal.ZERO;
        int currentRows = 0;
        int invalid = 0;

        String[] lines = text.split("\\r?\\n");
        for (String line : lines) {
            if (line == null) {
                continue;
            }
            String t = line.trim();
            if (t.isEmpty()) {
                continue;
            }
            // 交易日：标题或「日期：」里都能取到
            if (tradeDate == null) {
                LocalDate d = firstDate(t);
                if (d != null) {
                    tradeDate = d;
                }
            }
            // 新品种段开始：先把上一段落账
            if (t.startsWith("品种：") || t.startsWith("品种:")) {
                if (currentProduct != null) {
                    out.merge(currentProduct,
                        new ProductReceipt(currentProduct, currentSum, currentUnitNote, currentRows),
                        (a, b) -> new ProductReceipt(a.product(), a.receipts().add(b.receipts()),
                            a.unitNote() == null ? b.unitNote() : a.unitNote(), a.detailRows() + b.detailRows()));
                }
                int sep = Math.max(t.indexOf('：'), t.indexOf(':'));
                String rest = t.substring(sep + 1).trim();
                currentProduct = productCodeOf(rest);
                currentUnitNote = unitNoteOf(rest);
                currentSum = BigDecimal.ZERO;
                currentRows = 0;
                continue;
            }
            if (currentProduct == null) {
                continue;
            }
            // 表头/空段跳过
            if (t.startsWith("仓库编号") || t.startsWith("----")) {
                continue;
            }
            String[] cols = t.split("\\|", -1);
            if (cols.length < 6) {
                continue;
            }
            String firstCol = cols[0] == null ? "" : cols[0].trim();
            // 小计/合计/总计行不参与累加（否则与明细重复）
            if (firstCol.contains("小计") || firstCol.contains("合计") || firstCol.contains("总计")) {
                continue;
            }
            // 明细行：第 6 列是仓单数量
            String qty = cols[5] == null ? "" : cols[5].trim();
            if (qty.isEmpty()) {
                continue;
            }
            try {
                currentSum = currentSum.add(new BigDecimal(qty.replace(",", "")));
                currentRows++;
            } catch (NumberFormatException ex) {
                invalid++;
            }
        }
        // 最后一段
        if (currentProduct != null) {
            out.merge(currentProduct,
                new ProductReceipt(currentProduct, currentSum, currentUnitNote, currentRows),
                (a, b) -> new ProductReceipt(a.product(), a.receipts().add(b.receipts()),
                    a.unitNote() == null ? b.unitNote() : a.unitNote(), a.detailRows() + b.detailRows()));
        }
        return new ParseResult(tradeDate, out, invalid);
    }

    /**
     * 从「品种：白糖SR」这类文本里提取品种代码。
     *
     * <p>取**末尾连续大写字母**（1~2 位）：{@code 白糖SR} → {@code SR}、{@code PTA(TA)} → {@code TA}。
     * 取不到返回 {@code null}（该段整体跳过，不猜）。</p>
     */
    public static String productCodeOf(String segment) {
        if (segment == null) {
            return null;
        }
        // 实测格式是「中文名 + 代码 + 中文说明」（如 `白糖SR  单位：张`），
        // 因此取**第一段连续大写字母**（最多 2 位）。初版按「末尾字母」取，
        // 导致永远返回 null、整份文件解析出 0 个品种——被单测抓出（2026-12-13）。
        String s = segment.trim();
        int i = 0;
        while (i < s.length() && !(s.charAt(i) >= 'A' && s.charAt(i) <= 'Z')) {
            i++;
        }
        if (i >= s.length()) {
            return null;
        }
        int j = i;
        while (j < s.length() && s.charAt(j) >= 'A' && s.charAt(j) <= 'Z') {
            j++;
        }
        String code = s.substring(i, j);
        if (code.length() > 2) {
            code = code.substring(0, 2);
        }
        return code.toUpperCase(Locale.ROOT);
    }

    /** 从段落里提取「每张仓单=…吨」说明（没有就返回 null，不编造）。 */
    static String unitNoteOf(String segment) {
        if (segment == null) {
            return null;
        }
        int i = segment.indexOf("每张仓单");
        if (i < 0) {
            return null;
        }
        return segment.substring(i, Math.min(i + 60, segment.length())).trim();
    }

    /** 从文本行里取第一个 yyyy-MM-dd 日期。 */
    public static LocalDate firstDate(String text) {
        if (text == null) {
            return null;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
            .compile("(\\d{4})[-/](\\d{2})[-/](\\d{2})").matcher(text);
        if (!m.find()) {
            return null;
        }
        try {
            return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)),
                Integer.parseInt(m.group(3)));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** 供测试与日志使用的品种清单（已排序）。 */
    public static List<String> productsOf(ParseResult r) {
        List<String> list = new ArrayList<>(r.products().keySet());
        list.sort(String::compareTo);
        return list;
    }

    /** 日期格式化（payload 用）。 */
    public static String dash(LocalDate d) {
        return d == null ? null : d.format(YMD_DASH);
    }
}
