package com.quantpf.marketdata.importdata;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 文件导入的「一行行情」原始解析结果（P10）。
 *
 * <p>本 record 只承载**解析后**的值，不做任何单位换算——成交额口径由
 * {@link KlineImportTemplate#TURNOVER_UNIT} 钉死为「万元」，导入时直接按万元入库，
 * 不做元/万元互换（用户 2026-12-13 决策：全系统统一万元）。</p>
 *
 * <p>{@code lineNo} 为文件内的**物理行号**（1 起，含表头行），用于把错误精确报给使用者；
 * {@code error} 非空表示该行不可用，提交阶段必须整行跳过并计入 invalid。</p>
 *
 * @param lineNo           物理行号（1 起）
 * @param instrumentCode   标的代码（如 RB0 / 600000 / RB8888）
 * @param tradeDate        交易日
 * @param open             开盘价
 * @param high             最高价
 * @param low              最低价
 * @param close            收盘价
 * @param volume           成交量（手 / 股，沿用源口径，不做换算）
 * @param turnover         成交额（**万元**）
 * @param openInterest     持仓量（可空）
 * @param settlementPrice  结算价（可空）
 * @param error            行级错误原因；为空表示该行合法
 */
public record KlineImportRow(int lineNo, String instrumentCode, LocalDate tradeDate,
                             BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                             BigDecimal volume, BigDecimal turnover,
                             BigDecimal openInterest, BigDecimal settlementPrice,
                             String error) {

    /** 是否可用于入库。 */
    public boolean valid() {
        return error == null;
    }

    /** 返回一条附加错误原因的新行（保留已解析字段，便于使用者核对）。 */
    public KlineImportRow withError(String newError) {
        return new KlineImportRow(lineNo, instrumentCode, tradeDate, open, high, low, close,
            volume, turnover, openInterest, settlementPrice, newError);
    }

    /**
     * OHLC 与数值合法性校验（与 {@code KlineCollectionService#isBarValid} 同口径，
     * 但**在导入入口独立实现**：文件导入不经过采集链路，不能依赖其内部状态）。
     *
     * @return 错误原因；{@code null} 表示通过
     */
    public String validate() {
        if (instrumentCode == null || instrumentCode.isBlank()) {
            return "标的代码为空";
        }
        if (tradeDate == null) {
            return "交易日为空或格式非法（应为 yyyy-MM-dd 或 yyyyMMdd）";
        }
        if (open == null || high == null || low == null || close == null) {
            return "四价不全（open/high/low/close 必须都有值）";
        }
        if (open.signum() <= 0 || high.signum() <= 0 || low.signum() <= 0 || close.signum() <= 0) {
            return "价格必须大于 0";
        }
        if (high.compareTo(low) < 0) {
            return "最高价 < 最低价";
        }
        if (high.compareTo(open) < 0 || high.compareTo(close) < 0) {
            return "最高价不是四价中的最大值";
        }
        if (low.compareTo(open) > 0 || low.compareTo(close) > 0) {
            return "最低价不是四价中的最小值";
        }
        if (volume != null && volume.signum() < 0) {
            return "成交量为负";
        }
        if (turnover != null && turnover.signum() < 0) {
            return "成交额为负";
        }
        if (openInterest != null && openInterest.signum() < 0) {
            return "持仓量为负";
        }
        return null;
    }
}
