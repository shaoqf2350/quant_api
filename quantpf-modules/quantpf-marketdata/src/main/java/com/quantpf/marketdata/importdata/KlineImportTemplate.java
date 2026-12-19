package com.quantpf.marketdata.importdata;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 文件导入模板定义（P10，模板版本 {@link #TEMPLATE_VERSION}）。
 *
 * <h3>为什么模板要写死在代码里</h3>
 * <p>导入是**人工通道**，最容易出错的是「列名改了、顺序错位、单位记错」。
 * 因此模板列名固定、顺序不敏感（按列名取值）、缺失即报错——宁可让使用者改文件，
 * 也不让系统去猜。模板结构一旦变更必须递增 {@link #TEMPLATE_VERSION}，
 * 该值会写入 {@code pit_version}，用于事后区分「哪批数据按哪版模板导入」。</p>
 *
 * <h3>列定义（全部为小写，解析时对大小写与首尾空格宽容）</h3>
 * <pre>
 *   instrument_code  必填  标的代码（须已登记在 quantpf_instrument）
 *   trade_date       必填  交易日，支持 2024-01-02 / 20240102 / 2024/01/02
 *   open / high / low / close   必填  四价
 *   volume           选填  成交量（源口径，手/股，不做换算）
 *   turnover         选填  成交额，**单位万元**（全系统统一口径，导入不做换算）
 *   open_interest    选填  持仓量
 *   settlement_price 选填  结算价
 * </pre>
 *
 * <h3>元数据不由文件提供</h3>
 * <p>「来源 / 周期 / 复权口径 / 模板版本」四项属于**信任边界**上的信息，
 * 必须由调用方（HTTP 请求参数）显式给出；文件里写这些一律忽略，
 * 避免「文件自称来自某某平台」被直接采信。</p>
 */
public final class KlineImportTemplate {

    /** 模板版本（结构变更必须递增）。 */
    public static final String TEMPLATE_VERSION = "kline-csv-v1";

    /** 成交额单位（全系统统一，导入不做换算）。 */
    public static final String TURNOVER_UNIT = "万元";

    /** 必填列。 */
    public static final List<String> REQUIRED_COLUMNS =
        List.of("instrument_code", "trade_date", "open", "high", "low", "close");

    /** 选填列。 */
    public static final List<String> OPTIONAL_COLUMNS =
        List.of("volume", "turnover", "open_interest", "settlement_price");

    /** 允许出现的全部列（多出的列不算错误，但会被忽略并提示）。 */
    public static final Set<String> ALL_COLUMNS;

    static {
        Set<String> all = new LinkedHashSet<>(REQUIRED_COLUMNS);
        all.addAll(OPTIONAL_COLUMNS);
        ALL_COLUMNS = Set.copyOf(all);
    }

    /** 表头行样例（前端「下载模板」可直接用）。 */
    public static final String HEADER_SAMPLE = String.join(",",
        "instrument_code", "trade_date", "open", "high", "low", "close",
        "volume", "turnover", "open_interest", "settlement_price");

    /** 明确拒绝的扩展名：压缩包（Zip Slip 风险）与含宏的老格式。 */
    public static final List<String> BLOCKED_EXTENSIONS =
        List.of("zip", "rar", "7z", "gz", "tar", "bz2",
            "xlsm", "xltm", "xlsb", "xls");

    /** 支持的扩展名 → 对应的 source 后缀（写入 market_bar.source）。 */
    public static final List<String> SUPPORTED_EXTENSIONS = List.of("csv", "json", "jsonl", "txt", "xlsx");

    private KlineImportTemplate() {
    }

    /**
     * 取小写扩展名（不含点）。无扩展名返回空串。
     *
     * @throws IllegalArgumentException 扩展名在不支持或明确拒绝之列
     */
    public static String resolveExtension(String fileName) {
        String name = fileName == null ? "" : fileName.trim();
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) {
            throw new IllegalArgumentException("文件名缺少扩展名，无法判断格式（支持 " + SUPPORTED_EXTENSIONS + "）");
        }
        String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
        if (BLOCKED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("不允许的格式 ." + ext
                + "（压缩包与含宏工作簿一律拒绝；Excel 请另存为 .xlsx 或 .csv）");
        }
        if (!SUPPORTED_EXTENSIONS.contains(ext)) {
            throw new IllegalArgumentException("不支持的格式 ." + ext + "（支持 " + SUPPORTED_EXTENSIONS + "）");
        }
        return ext;
    }

    /** 扩展名是否按 Excel 解析。 */
    public static boolean isExcel(String ext) {
        return "xlsx".equals(ext);
    }

    /** 扩展名是否按 JSON 解析。 */
    public static boolean isJson(String ext) {
        return "json".equals(ext) || "jsonl".equals(ext);
    }

    /**
     * 校验表头：必填列必须全部出现（大小写、首尾空格不敏感）。
     *
     * @return 缺失的必填列；空列表表示表头合法
     */
    public static List<String> missingRequiredColumns(List<String> headers) {
        Set<String> present = new LinkedHashSet<>();
        if (headers != null) {
            for (String h : headers) {
                if (h != null && !h.isBlank()) {
                    present.add(h.trim().toLowerCase(Locale.ROOT));
                }
            }
        }
        List<String> missing = new ArrayList<>();
        for (String req : REQUIRED_COLUMNS) {
            if (!present.contains(req)) {
                missing.add(req);
            }
        }
        return missing;
    }

    /** 把任意写法（大小写/空格/中划线）归一到标准列名，未知列返回其小写形式。 */
    public static String normalizeColumn(String raw) {
        if (raw == null) {
            return "";
        }
        String v = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(" ", "_");
        return v;
    }
}
