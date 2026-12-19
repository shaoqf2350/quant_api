package com.quantpf.domain.vo;

import com.quantpf.domain.entity.MarketBarAdjusted;
import io.github.linpeilie.annotations.AutoMapper;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 复权行情视图对象（对应 V1_56_0 新增表 {@code quantpf_market_bar_adjusted}）。
 *
 * <p>与 {@link MarketBarVo} 的区别：本 VO 带 {@code adjustFlag}（qfq/hfq）、
 * {@code adjustFactor} 与 {@code baseBarPkId}，用于前端区分「这是复权后的价格」，
 * 并能反查对应不复权行。</p>
 */
@Data
@AutoMapper(target = MarketBarAdjusted.class)
public class MarketBarAdjustedVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 标的ID */
    private Long instrumentId;

    /** 周期 */
    private String timeframe;

    /** K线时间 */
    private LocalDateTime barTime;

    /** 复权口径：qfq/hfq */
    private String adjustFlag;

    /** 来源 */
    private String source;

    /** 开盘价（复权后） */
    private BigDecimal openPrice;

    /** 最高价（复权后） */
    private BigDecimal highPrice;

    /** 最低价（复权后） */
    private BigDecimal lowPrice;

    /** 收盘价（复权后） */
    private BigDecimal closePrice;

    /** 成交量（股） */
    private BigDecimal volume;

    /** 成交额；源不提供时为 null */
    private BigDecimal turnover;

    /** 换手率；源不提供时为 null */
    private BigDecimal turnoverRate;

    /** 对应不复权行 pk_id */
    private Long baseBarPkId;

    /** 复权因子 */
    private BigDecimal adjustFactor;

    /** 复权算法版本 */
    private String pitVersion;

    /** 首次可用时间 */
    private LocalDateTime availableAt;

    /** READY/PARTIAL */
    private String qualityStatus;

    /** 备注 */
    private String remark;

    /** 标的代码（关联 quantpf_instrument；缺失为 null，前端显示“-”） */
    private String instrumentCode;

    /** 标的名称（关联 quantpf_instrument；缺失为 null，前端显示“-”） */
    private String instrumentName;

    /** 创建时间 */
    private LocalDateTime createdAt;
}
