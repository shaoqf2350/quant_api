package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.quantpf.domain.handler.UtcLocalDateTimeTypeHandler;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.Accessors;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 复权行情（qfq/hfq）实体，对应 {@code quantpf_market_bar_adjusted}（V1_56_0）。
 *
 * <p><b>为什么不复用 {@link MarketBar}：</b>主表唯一键是
 * {@code (instrument_id, timeframe, bar_time)}，不含复权口径，一个标的同一天只能存一行，
 * 导致不复权/前复权/后复权无法并存（实测腾讯前复权 9 根全部撞键）。本表把
 * {@code adjust_flag} 与 {@code source} 纳入唯一键，实现多口径并存。</p>
 *
 * <p><b>口径硬约束：</b>{@code adjustFlag} 只允许 {@code qfq}/{@code hfq}。
 * 不复权一律写 {@link MarketBar}（主表），<b>不得双写本表</b>，否则同一天会出现两份事实源。</p>
 *
 * <p>{@code baseBarPkId} 指向对应不复权行的 {@code pk_id}（可空）：用于反查原始价、
 * 计算复权因子与做一致性校验；跨来源或早期无对应行时为 NULL，不强行填充。</p>
 *
 * @author QuantPF
 */
@Data
@NoArgsConstructor
@Accessors(chain = true)
@EqualsAndHashCode(callSuper = false)
@TableName(value = "quantpf_market_bar_adjusted", autoResultMap = true)
public class MarketBarAdjusted {

    /** 主键（雪花ID）。 */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 标的ID，关联 {@code quantpf_instrument.pk_id}。 */
    @TableField("instrument_id")
    private Long instrumentId;

    /** 周期：DAY/WEEK/MONTH。 */
    @TableField("timeframe")
    private String timeframe;

    /** K线时间（UTC，取交易日 00:00，与主表同口径）。 */
    @TableField(value = "bar_time", typeHandler = UtcLocalDateTimeTypeHandler.class)
    private LocalDateTime barTime;

    /** 复权口径：qfq 前复权 / hfq 后复权；禁止 none。 */
    @TableField("adjust_flag")
    private String adjustFlag;

    /** 来源编码，如 TENCENT。 */
    @TableField("source")
    private String source;

    /** 开盘价（复权后）。 */
    @TableField("open_price")
    private BigDecimal openPrice;

    /** 最高价（复权后）。 */
    @TableField("high_price")
    private BigDecimal highPrice;

    /** 最低价（复权后）。 */
    @TableField("low_price")
    private BigDecimal lowPrice;

    /** 收盘价（复权后）。 */
    @TableField("close_price")
    private BigDecimal closePrice;

    /** 成交量，统一为「股」（源为手时已×100）。 */
    @TableField("volume")
    private BigDecimal volume;

    /** 成交额；源不提供时为 NULL，不填 0。 */
    @TableField("turnover")
    private BigDecimal turnover;

    /** 换手率；源不提供时为 NULL，不填 0。 */
    @TableField("turnover_rate")
    private BigDecimal turnoverRate;

    /** 对应不复权行的 pk_id（可空）。 */
    @TableField("base_bar_pk_id")
    private Long baseBarPkId;

    /** 复权因子（close_adjusted/close_raw）；无法确定时为 NULL。 */
    @TableField("adjust_factor")
    private BigDecimal adjustFactor;

    /** 复权算法/版本标识，如 qfq-daily-v1。 */
    @TableField("pit_version")
    private String pitVersion;

    /** 首次可用时间（UTC，点时查询用）。 */
    @TableField(value = "available_at", typeHandler = UtcLocalDateTimeTypeHandler.class)
    private LocalDateTime availableAt;

    /** READY/PARTIAL。 */
    @TableField("quality_status")
    private String qualityStatus;

    /** 创建时间（DB 默认，不由应用写入）。 */
    @TableField(value = "created_at", insertStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER,
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER)
    private LocalDateTime createdAt;

    /** 更新时间（DB 自动维护）。 */
    @TableField(value = "updated_at", insertStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER,
        updateStrategy = com.baomidou.mybatisplus.annotation.FieldStrategy.NEVER)
    private LocalDateTime updatedAt;

    /** 备注（采集批次、异常说明等）。 */
    @TableField("remark")
    private String remark;
}
