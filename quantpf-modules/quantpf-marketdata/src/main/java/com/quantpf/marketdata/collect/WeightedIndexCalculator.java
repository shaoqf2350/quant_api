package com.quantpf.marketdata.collect;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 加权线（8888）合成计算器——纯函数，无 IO，便于单测与复算。
 *
 * <p><b>授权前提</b>（用户 2026-12-13）：「如果计算结果能和那些平台一致，我允许你计算」。
 * 因此本类必须做到：算法完整公开、参数显式、结果可逐值复算与交叉校验。</p>
 *
 * <h3>算法定义（weighted-oi-v1）</h3>
 * <p>对某品种某交易日的全部**在市合约**（持仓量 &gt; 0 且价格有效）：</p>
 * <pre>
 *   收盘价 wClose = Σ(close_i × oi_i) / Σ(oi_i)
 *   开盘价 wOpen  = Σ(open_i  × oi_i) / Σ(oi_i)
 *   最高价 wHigh  = Σ(high_i  × oi_i) / Σ(oi_i)
 *   最低价 wLow   = Σ(low_i   × oi_i) / Σ(oi_i)
 *   成交量 wVol   = Σ(volume_i)            // 线性加总（手）
 *   持仓量 wOI    = Σ(oi_i)                // 线性加总（手）
 *   成交额 wTurn  = Σ(turnover_i)          // 线性加总（万元；全系统统一「万元」口径）
 * </pre>
 *
 * <p><b>为什么用持仓量加权而不是成交量加权</b>：持仓量代表"仍存续的合约规模"，
 * 是国内外商品指数（含南华、文华加权）的通行口径；成交量加权会因日内换手剧烈放大
 * 近月合约影响，与平台常见 8888 序列不一致。本实现固定持仓量口径，并在
 * {@code pit_version} 中写明版本，便于将来切换口径时区分。</p>
 *
 * <p><b>不做的近似</b>：</p>
 * <ul>
 *   <li>不剔除近月/远月：平台口径通常包含全部在市合约，剔除会造成系统性偏差；</li>
 *   <li>不补价：某合约缺收盘价时该合约整体退出当日加权（而不是用昨收代替），
 *       并在结果的 {@code excludedContracts} 中如实计数；</li>
 *   <li>不做跨日链接（不连续拼接）：本算法只做「同日横截面加权」，
 *       与"主连"的换月链接是两件不同的事，不能混为一谈。</li>
 * </ul>
 */
@Component
public class WeightedIndexCalculator {

    /** 算法版本标识，写入 {@code pit_version}；口径变更必须递增。 */
    public static final String VERSION = "weighted-oi-v1";

    /** 加权序列的来源标识（写入 market_bar.source），与原生来源明确区分。 */
    public static final String SOURCE = "DERIVED_WEIGHTED";

    /**
     * 成交额单位（用户 2026-12-13 决策，覆盖原 D4 结论）。
     *
     * <p><b>全系统成交额统一「万元」</b>：存储与展示都用万元，<b>不做</b>元/万元互换。
     * 交易所官网日行情原生即万元；东财源为元，已在采集入口
     * {@code KlineCollectionService.normalizeTurnover} 统一除以 10000。
     * 本计算器因此可直接线性加总，不需要任何单位换算。</p>
     */
    public static final String TURNOVER_UNIT = "万元";

    /** 计算精度：中间计算保留 12 位，输出保留 8 位（与库 decimal(24,8) 对齐）。 */
    private static final MathContext MC = new MathContext(12, RoundingMode.HALF_UP);
    private static final int SCALE = 8;

    /**
     * 加权结果。
     *
     * @param product      品种代码
     * @param open         加权开盘
     * @param high         加权最高
     * @param low          加权最低
     * @param close        加权收盘
     * @param volume       成交量合计（手）
     * @param openInterest 持仓量合计（手）
     * @param turnover     成交额合计（万元，系统统一口径，不做换算）
     * @param usedCount    参与加权的合约数
     * @param excludedCount 因价格/持仓无效被排除的合约数
     * @param minContract  参与加权的最早交割月（用于展示成分结构）
     * @param maxContract  参与加权的最晚交割月
     */
    public record WeightedQuote(String product, BigDecimal open, BigDecimal high, BigDecimal low,
                                BigDecimal close, BigDecimal volume, BigDecimal openInterest,
                                BigDecimal turnover, int usedCount, int excludedCount,
                                String minContract, String maxContract) {
    }

    /**
     * 对单日单品种的全部合约做持仓量加权。
     *
     * @param product 品种代码
     * @param quotes  该品种当日全部合约行情（不要求已排序）
     * @return 加权结果；无有效合约时返回 {@code null}（调用方须按缺失处理，不得填 0）
     */
    public WeightedQuote compute(String product, List<ExchangeDailyAdapter.ContractQuote> quotes) {
        if (product == null || quotes == null || quotes.isEmpty()) {
            return null;
        }
        BigDecimal sumOi = BigDecimal.ZERO;
        BigDecimal sumCloseOi = BigDecimal.ZERO;
        BigDecimal sumOpenOi = BigDecimal.ZERO;
        BigDecimal sumHighOi = BigDecimal.ZERO;
        BigDecimal sumLowOi = BigDecimal.ZERO;
        BigDecimal sumVol = BigDecimal.ZERO;
        BigDecimal sumTurn = BigDecimal.ZERO;
        int used = 0;
        int excluded = 0;
        List<String> contracts = new ArrayList<>();

        for (ExchangeDailyAdapter.ContractQuote q : quotes) {
            BigDecimal oi = q.openInterest();
            // 持仓量必须为正才具备权重意义；0 或缺失的合约（如已摘牌、未上市）直接排除
            if (oi == null || oi.compareTo(BigDecimal.ZERO) <= 0) {
                excluded++;
                continue;
            }
            // 四价齐全才参与加权，避免用部分价位造成高低失真
            if (q.open() == null || q.high() == null || q.low() == null || q.close() == null) {
                excluded++;
                continue;
            }
            BigDecimal w = oi;
            sumOi = sumOi.add(w);
            sumCloseOi = sumCloseOi.add(q.close().multiply(w, MC));
            sumOpenOi = sumOpenOi.add(q.open().multiply(w, MC));
            sumHighOi = sumHighOi.add(q.high().multiply(w, MC));
            sumLowOi = sumLowOi.add(q.low().multiply(w, MC));
            sumVol = sumVol.add(q.volume() == null ? BigDecimal.ZERO : q.volume());
            sumTurn = sumTurn.add(q.turnover() == null ? BigDecimal.ZERO : q.turnover());
            if (q.contract() != null) {
                contracts.add(q.contract());
            }
            used++;
        }
        if (used == 0 || sumOi.compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }
        contracts.sort(Comparator.naturalOrder());
        return new WeightedQuote(product,
            sumOpenOi.divide(sumOi, SCALE, RoundingMode.HALF_UP),
            sumHighOi.divide(sumOi, SCALE, RoundingMode.HALF_UP),
            sumLowOi.divide(sumOi, SCALE, RoundingMode.HALF_UP),
            sumCloseOi.divide(sumOi, SCALE, RoundingMode.HALF_UP),
            sumVol.setScale(SCALE, RoundingMode.HALF_UP),
            sumOi.setScale(SCALE, RoundingMode.HALF_UP),
            sumTurn.setScale(SCALE, RoundingMode.HALF_UP),
            used, excluded,
            contracts.isEmpty() ? null : contracts.get(0),
            contracts.isEmpty() ? null : contracts.get(contracts.size() - 1));
    }

    /**
     * 用「同一批合约的另一个数据源」复算并与库内值比对（加权校验的核心）。
     *
     * <p>校验规则：四价相对误差均 ≤ {@code tolerance}（默认 1e-4，即万分之一）视为一致。
     * 之所以不用绝对相等：不同来源的合约范围可能有极细微差异（新增/摘牌当日），
     * 万分之一以内不影响技术分析，但超过即说明算法或数据有问题，必须报不一致。</p>
     *
     * @return 校验结论；{@code consistent=false} 时 {@code detail} 说明差在哪一项
     */
    public VerifyResult verify(WeightedQuote expected, WeightedQuote actual, BigDecimal tolerance) {
        if (expected == null || actual == null) {
            return new VerifyResult(false, "缺失值：expected 或 actual 为 null", null);
        }
        BigDecimal tol = tolerance == null ? new BigDecimal("0.0001") : tolerance;
        BigDecimal maxRel = BigDecimal.ZERO;
        String worst = null;
        for (String field : List.of("open", "high", "low", "close")) {
            BigDecimal e = fieldOf(expected, field);
            BigDecimal a = fieldOf(actual, field);
            if (e == null || a == null) {
                return new VerifyResult(false, field + " 缺失（expected=" + e + ", actual=" + a + "）", null);
            }
            if (e.compareTo(BigDecimal.ZERO) == 0) {
                if (a.compareTo(BigDecimal.ZERO) != 0) {
                    return new VerifyResult(false, field + " 基准为0但对照非0（" + a + "）", null);
                }
                continue;
            }
            BigDecimal rel = a.subtract(e).abs().divide(e.abs(), 12, RoundingMode.HALF_UP);
            if (rel.compareTo(maxRel) > 0) {
                maxRel = rel;
                worst = field;
            }
        }
        boolean ok = maxRel.compareTo(tol) <= 0;
        String detail = ok
            ? "四价最大相对误差 " + maxRel.stripTrailingZeros().toPlainString() + "（" + worst + "）"
            : "四价最大相对误差 " + maxRel.stripTrailingZeros().toPlainString() + "（" + worst
                + "）超过容差 " + tol.toPlainString();
        return new VerifyResult(ok, detail, maxRel);
    }

    /** 校验结论。 */
    public record VerifyResult(boolean consistent, String detail, BigDecimal maxRelativeError) {
    }

    private static BigDecimal fieldOf(WeightedQuote q, String field) {
        return switch (field) {
            case "open" -> q.open();
            case "high" -> q.high();
            case "low" -> q.low();
            case "close" -> q.close();
            default -> null;
        };
    }
}
