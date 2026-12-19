package com.quantpf.marketdata.collect;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;

/**
 * 断点续跑窗口计算器（P3）——纯函数，无 IO，便于单测与复算。
 *
 * <h3>要解决的问题</h3>
 * <p>一次采集可能跑几天（如 5 年日线倒推），中途因限流/网络/Token 过期而失败。
 * 如果重跑只能「从头再来」，既浪费请求、又更容易再次触发限流。
 * 因此需要从**已经成功写入的最后一根 K 线之后**接着跑。</p>
 *
 * <h3>依据从哪来（不额外建表）</h3>
 * <p>采集任务表 {@code quantpf_data_collection_task} 里已有两个字段够用：</p>
 * <ul>
 *   <li>{@code request_params}（JSON）：原始请求的 {@code begDate}/{@code endDate}；</li>
 *   <li>{@code success_scope}（文本）：形如 {@code inserted=6;...;coverage=2026-11-27..2026-12-04;...}
 *       其中 {@code coverage=最早..最晚} 就是**实际落库的日期范围**。</li>
 * </ul>
 *
 * <h3>规则（逐条可验算）</h3>
 * <ol>
 *   <li>解析出 coverage 的右端 {@code maxBar}；</li>
 *   <li>{@code maxBar} 有效且 &lt; 请求结束日 → 续跑窗口 = {@code maxBar+1 .. 请求结束日}；</li>
 *   <li>{@code maxBar} 有效且 &gt;= 请求结束日 → **无需续跑**（已覆盖完）；</li>
 *   <li>coverage 缺失或为 {@code EMPTY} → 从**请求起始日**重跑（没有任何成功落库的锚点）；</li>
 *   <li>结束日不得超过「今天」（市场本地日），避免采集未来窗口；</li>
 *   <li>算出的起始日 &gt; 结束日 → 无需续跑。</li>
 * </ol>
 */
public final class KlineResumePlanner {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private KlineResumePlanner() {
    }

    /**
     * 续跑计划。
     *
     * @param begDate    续跑起始日（yyyyMMdd）；{@code needResume=false} 时无意义
     * @param endDate    续跑结束日（yyyyMMdd）
     * @param needResume 是否还需要续跑
     * @param reason     人类可读的判断依据（会写进日志与响应，便于排障）
     */
    public record Plan(String begDate, String endDate, boolean needResume, String reason) {
    }

    /**
     * 计算续跑窗口。
     *
     * @param successScope 任务的成功范围文本（含 {@code coverage=a..b}），可为 null
     * @param reqBegDate   原始请求起始日（yyyyMMdd）
     * @param reqEndDate   原始请求结束日（yyyyMMdd）
     * @param today        市场本地「今天」
     */
    public static Plan compute(String successScope, String reqBegDate, String reqEndDate, LocalDate today) {
        LocalDate reqBeg = parse(reqBegDate);
        LocalDate reqEnd = parse(reqEndDate);
        if (reqBeg == null || reqEnd == null) {
            return new Plan(null, null, false, "原始请求日期缺失或非法，无法计算续跑窗口");
        }
        // 结束日不得超过今天：采集未来窗口没有意义
        LocalDate end = reqEnd.isAfter(today) ? today : reqEnd;

        LocalDate maxBar = parseCoverageMax(successScope);
        LocalDate beg;
        String reason;
        if (maxBar == null) {
            // 没有任何成功锚点：从头重跑
            beg = reqBeg;
            reason = "无有效 coverage 锚点（任务失败时未记录或为空），从原始起始日重跑";
        } else if (!maxBar.isBefore(end)) {
            return new Plan(null, null, false,
                "coverage 已覆盖到 " + maxBar.format(YMD_DASH) + "（>= 请求结束日 "
                    + end.format(YMD_DASH) + "），无需续跑");
        } else {
            beg = maxBar.plusDays(1);
            reason = "从已成功最后一根 K 线 " + maxBar.format(YMD_DASH) + " 的次日续跑";
        }

        if (beg.isAfter(end)) {
            return new Plan(null, null, false,
                "续跑起始日 " + beg.format(YMD_DASH) + " 晚于结束日 " + end.format(YMD_DASH) + "，无需续跑");
        }
        return new Plan(beg.format(YMD), end.format(YMD), true, reason);
    }

    /**
     * 从 success_scope 文本中解析 {@code coverage=<最早>..<最晚>} 的右端。
     *
     * <p>容忍三种情况：字段缺失、{@code coverage=EMPTY}（窗口内无有效行）、以及
     * {@code ..} 前后带空格。解析不出来的任何情况都返回 {@code null}（调用方按「无锚点」处理）。</p>
     */
    static LocalDate parseCoverageMax(String successScope) {
        if (successScope == null || successScope.isBlank()) {
            return null;
        }
        for (String token : successScope.split(";")) {
            String t = token.trim();
            if (!t.startsWith("coverage=")) {
                continue;
            }
            String v = t.substring("coverage=".length()).trim();
            if (v.isEmpty() || "EMPTY".equalsIgnoreCase(v)) {
                return null;
            }
            int dots = v.indexOf("..");
            if (dots < 0) {
                return null;
            }
            String right = v.substring(dots + 2).trim();
            return parse(right);
        }
        return null;
    }

    /** 解析日期：支持 yyyyMMdd 与 yyyy-MM-dd；失败返回 null（不抛异常，由调用方决定语义）。 */
    static LocalDate parse(String v) {
        if (v == null || v.isBlank()) {
            return null;
        }
        String s = v.trim();
        try {
            if (s.length() == 8 && s.chars().allMatch(Character::isDigit)) {
                return LocalDate.parse(s, YMD);
            }
            return LocalDate.parse(s, YMD_DASH);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * 由标的代码与交易所推导供应商 symbol（断点续跑用：{@code request_params} 历史上没存 symbol）。
     *
     * <ul>
     *   <li>深交所 {@code SZSE} → {@code sz} + 代码（如 000001 → sz000001）</li>
     *   <li>上交所 {@code SSE} → {@code sh} + 代码（如 600000 → sh600000）</li>
     *   <li>其他（期货主连如 RB0）→ 代码原样</li>
     * </ul>
     */
    public static String deriveSymbol(String instrumentCode, String exchangeCode) {
        if (instrumentCode == null || instrumentCode.isBlank()) {
            return null;
        }
        String code = instrumentCode.trim();
        if (exchangeCode == null) {
            return code;
        }
        return switch (exchangeCode.toUpperCase()) {
            case "SZSE" -> "sz" + code;
            case "SSE" -> "sh" + code;
            default -> code;
        };
    }

    /**
     * 由标的代码与交易所推导东财 secid（沪市 {@code 1.}、深市 {@code 0.}）。
     *
     * @return 推导不出时返回 {@code null}（期货等），调用方应要求显式传入
     */
    public static String deriveSecid(String instrumentCode, String exchangeCode) {
        if (instrumentCode == null || instrumentCode.isBlank() || exchangeCode == null) {
            return null;
        }
        String code = instrumentCode.trim();
        return switch (exchangeCode.toUpperCase()) {
            case "SSE" -> "1." + code;
            case "SZSE" -> "0." + code;
            default -> null;
        };
    }
}
