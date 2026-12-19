package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * K 线行情实体（《详设_1 §14》，映射既有表 quantpf_market_bar）。
 * <p>V1_17_0 起主键统一为 pk_id（与旧 id 同值回填）；旧 id 列保留 AUTO_INCREMENT+UNIQUE 兼容。</p>
 */
@Data
@TableName("quantpf_market_bar")
public class MarketBar implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID；V1_17_0 起 pk_id 列为表主键，与旧 id 同值回填；旧 id 列保留兼容一个版本） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long id;

    /** 标的ID */
    private Long instrumentId;

    /** 周期（30M/DAY/WEEK/MONTH） */
    private String timeframe;

    /** K线时间 */
    @com.baomidou.mybatisplus.annotation.TableField(value = "bar_time", typeHandler =
        com.quantpf.domain.handler.UtcLocalDateTimeTypeHandler.class)
    private LocalDateTime barTime;

    /** 开盘价 */
    private BigDecimal openPrice;

    /** 最高价 */
    private BigDecimal highPrice;

    /** 最低价 */
    private BigDecimal lowPrice;

    /** 收盘价 */
    private BigDecimal closePrice;

    /** 成交量 */
    private BigDecimal volume;

    /** 成交额 */
    private BigDecimal turnover;

    /** 来源 */
    private String source;

    /** 创建时间（既有表 created_at 列） */
    @com.baomidou.mybatisplus.annotation.TableField(value = "created_at", typeHandler =
        com.quantpf.domain.handler.UtcLocalDateTimeTypeHandler.class)
    private LocalDateTime createdAt;

    /** 换手率（V1_39_0 新增列 turnover_rate）。 */
    @com.baomidou.mybatisplus.annotation.TableField("turnover_rate")
    private BigDecimal turnoverRate;

    /** 首次可用时刻（V1_39_0 新增列 available_at，历史行为 NULL）。 */
    @com.baomidou.mybatisplus.annotation.TableField(value = "available_at", typeHandler =
        com.quantpf.domain.handler.UtcLocalDateTimeTypeHandler.class)
    private LocalDateTime availableAt;

    /** 复权标志（V1_39_0 新增列 adjust_flag）。 */
    @com.baomidou.mybatisplus.annotation.TableField("adjust_flag")
    private String adjustFlag;

    /** 持仓量（V1_39_0 新增列 open_interest；期货专用，股票为空）。 */
    @com.baomidou.mybatisplus.annotation.TableField("open_interest")
    private BigDecimal openInterest;

    /** 结算价（V1_39_0 新增列 settlement_price；期货专用，股票为空）。 */
    @com.baomidou.mybatisplus.annotation.TableField("settlement_price")
    private BigDecimal settlementPrice;

    /**
     * 点时版本（库里既有列 pit_version，本实体此前未映射）。
     *
     * <p>D1 provider 用该列识别 {@code SYNTH-} 前缀的占位行；
     * 加权派生行写入 {@code weighted-oi-v1}，周/月派生行写入 {@code ohlcv-calendar-v1}，
     * 从而「原生 / 合成 / 派生」三类数据在库内可机器区分。</p>
     */
    @com.baomidou.mybatisplus.annotation.TableField("pit_version")
    private String pitVersion;
}