package com.quantpf.marketdata.service;

import com.quantpf.domain.bo.MarketBarBo;
import com.quantpf.domain.enums.MarketDomain;
import com.quantpf.domain.vo.MarketBarVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

import java.time.LocalDateTime;

/**
 * K 线行情服务（《详设_1 §14》）。
 */
public interface IMarketBarService {

    /**
     * 分页查询 K 线（《2026-12-08-K线列表展示与查询增强-详细设计》§5：keyword/所属市场域/起止时间）。
     *
     * @param instrumentId 标的ID（可空）
     * @param timeframe    周期（可空）
     * @param keyword      标的代码/名称模糊检索（可空，空串=不过滤）
     * @param marketDomain 所属市场域（可空）
     * @param startTime    开始时间（可空，ISO DATE_TIME，闭区间）
     * @param endTime      结束时间（可空，ISO DATE_TIME，闭区间）
     * @param pageQuery    分页参数
     */
    PageResult<MarketBarVo> queryBarPage(Long instrumentId, String timeframe, String keyword, MarketDomain marketDomain,
                                         LocalDateTime startTime, LocalDateTime endTime, PageQuery pageQuery);

    /**
     * 查询单条 K 线详情。
     */
    MarketBarVo queryBarById(Long id);

    /**
     * K 线增量导入（§14.2 合法性校验 + §14.3 INCREMENTAL 增量去重）。
     *
     * @param bo K线表单
     */
    void importBar(MarketBarBo bo);
}