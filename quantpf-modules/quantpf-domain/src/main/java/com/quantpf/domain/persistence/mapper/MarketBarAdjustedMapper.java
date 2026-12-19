package com.quantpf.domain.persistence.mapper;

import com.quantpf.domain.entity.MarketBarAdjusted;
import com.quantpf.domain.vo.MarketBarAdjustedVo;
import org.dromara.common.mybatis.core.mapper.BaseMapperPlus;

/**
 * 复权行情 Mapper（映射 V1_56_0 新增表 {@code quantpf_market_bar_adjusted}）。
 *
 * <p>与 {@link MarketBarMapper} 并列：主表存不复权，本表存 qfq/hfq。
 * 唯一键为 {@code (instrument_id, timeframe, bar_time, adjust_flag, source)}，
 * 因此同一标的同一天可同时存在前复权、后复权与多个来源。</p>
 */
public interface MarketBarAdjustedMapper extends BaseMapperPlus<MarketBarAdjusted, MarketBarAdjustedVo> {
}
