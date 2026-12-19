package com.quantpf.research.factor;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯函数日线技术因子计算器（Step 2B / REQ-06）：MA5/10/20/60、MACD(12,26,9)、KDJ(9,3,3)。
 *
 * <p>铁律：历史窗口不足时对应指标严格返回 {@code null}，严禁填 0。</p>
 */
public final class DailyFactorCalculator {

    private static final int SCALE = 6;
    private static final BigDecimal TWO = BigDecimal.valueOf(2);
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    private DailyFactorCalculator() {
    }

    public record BarInput(LocalDate tradeDate, BigDecimal high, BigDecimal low, BigDecimal close) {
    }

    public record FactorOutput(
        LocalDate tradeDate,
        BigDecimal ma5,
        BigDecimal ma10,
        BigDecimal ma20,
        BigDecimal ma60,
        BigDecimal macdDif,
        BigDecimal macdDea,
        BigDecimal macdHist,
        BigDecimal kdjK,
        BigDecimal kdjD,
        BigDecimal kdjJ
    ) {
    }

    /**
     * 输入必须按 tradeDate 升序排列。
     */
    public static List<FactorOutput> calculate(List<BarInput> bars) {
        List<FactorOutput> results = new ArrayList<>(bars.size());
        if (bars.isEmpty()) {
            return results;
        }

        BigDecimal ema12 = null;
        BigDecimal ema26 = null;
        BigDecimal dea = null;
        BigDecimal kVal = BigDecimal.valueOf(50);
        BigDecimal dVal = BigDecimal.valueOf(50);

        for (int i = 0; i < bars.size(); i++) {
            BarInput bar = bars.get(i);
            BigDecimal close = bar.close();

            BigDecimal ma5 = sma(bars, i, 5);
            BigDecimal ma10 = sma(bars, i, 10);
            BigDecimal ma20 = sma(bars, i, 20);
            BigDecimal ma60 = sma(bars, i, 60);

            // MACD(12, 26, 9)：不足 26 日时 DIF/DEA/HIST 返回 null
            BigDecimal dif = null;
            BigDecimal macdDeaOut = null;
            BigDecimal macdHistOut = null;
            if (close != null) {
                ema12 = ema12 == null ? close : ema(ema12, close, 12);
                ema26 = ema26 == null ? close : ema(ema26, close, 26);
                if (i >= 25) {
                    dif = ema12.subtract(ema26).setScale(SCALE, RoundingMode.HALF_UP);
                    dea = dea == null ? dif : ema(dea, dif, 9);
                    macdDeaOut = dea.setScale(SCALE, RoundingMode.HALF_UP);
                    macdHistOut = dif.subtract(dea).multiply(TWO).setScale(SCALE, RoundingMode.HALF_UP);
                }
            }

            // KDJ(9, 3, 3)：不足 9 日时 K/D/J 返回 null
            BigDecimal kOut = null;
            BigDecimal dOut = null;
            BigDecimal jOut = null;
            if (i >= 8 && close != null) {
                BigDecimal highest = null;
                BigDecimal lowest = null;
                boolean validWindow = true;
                for (int w = i - 8; w <= i; w++) {
                    BarInput wb = bars.get(w);
                    if (wb.high() == null || wb.low() == null) {
                        validWindow = false;
                        break;
                    }
                    highest = highest == null ? wb.high() : highest.max(wb.high());
                    lowest = lowest == null ? wb.low() : lowest.min(wb.low());
                }
                if (validWindow && highest != null && lowest != null) {
                    BigDecimal diff = highest.subtract(lowest);
                    BigDecimal rsv = diff.compareTo(BigDecimal.ZERO) == 0
                        ? BigDecimal.valueOf(50)
                        : close.subtract(lowest).multiply(HUNDRED).divide(diff, SCALE, RoundingMode.HALF_UP);
                    kVal = kVal.multiply(TWO).add(rsv).divide(BigDecimal.valueOf(3), SCALE, RoundingMode.HALF_UP);
                    dVal = dVal.multiply(TWO).add(kVal).divide(BigDecimal.valueOf(3), SCALE, RoundingMode.HALF_UP);
                    BigDecimal jVal = kVal.multiply(BigDecimal.valueOf(3)).subtract(dVal.multiply(TWO))
                        .setScale(SCALE, RoundingMode.HALF_UP);
                    kOut = kVal;
                    dOut = dVal;
                    jOut = jVal;
                }
            }

            results.add(new FactorOutput(
                bar.tradeDate(), ma5, ma10, ma20, ma60,
                dif, macdDeaOut, macdHistOut,
                kOut, dOut, jOut
            ));
        }
        return results;
    }

    private static BigDecimal sma(List<BarInput> bars, int idx, int period) {
        if (idx + 1 < period) {
            return null;
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (int j = idx - period + 1; j <= idx; j++) {
            BigDecimal c = bars.get(j).close();
            if (c == null) {
                return null;
            }
            sum = sum.add(c);
        }
        return sum.divide(BigDecimal.valueOf(period), SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal ema(BigDecimal prevEma, BigDecimal value, int period) {
        BigDecimal alpha = TWO.divide(BigDecimal.valueOf(period + 1L), 10, RoundingMode.HALF_UP);
        return value.subtract(prevEma).multiply(alpha).add(prevEma);
    }
}
