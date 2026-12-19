package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.MarketBar;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * K 线行情视图对象（§14）。
 */
@Data
@AutoMapper(target = MarketBar.class)
public class MarketBarVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（既有表 id） */
    private Long id;

    /** 标的ID */
    private Long instrumentId;

    /** 周期 */
    private String timeframe;

    /** K线时间 */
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

    /** 标的代码（关联 quantpf_instrument；关联缺失为 null，前端显示“-”） */
    private String instrumentCode;

    /** 标的名称（关联 quantpf_instrument；关联缺失为 null，前端显示“-”） */
    private String instrumentName;

    /** 所属市场（MarketDomain 映射：股票/期货/外汇/美股/币圈/指数/其他） */
    private String marketLabel;

    /** 创建时间 */
    private LocalDateTime createdAt;
}