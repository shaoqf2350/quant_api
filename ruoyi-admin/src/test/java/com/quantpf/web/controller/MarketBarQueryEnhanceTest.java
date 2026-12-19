package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.enums.MarketDomain;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.domain.vo.MarketBarVo;
import com.quantpf.marketdata.service.impl.MarketBarServiceImpl;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;

/**
 * K 线查询增强（R1/R2/R3/R6）服务层测试：
 * keyword 代码 OR 名称、所属市场域筛选（与展示共用 MarketDomain.resolve）、关联回填、空命中短路。
 */
class MarketBarQueryEnhanceTest {

    /** 纯单测无 MyBatis 会话：先初始化实体 TableInfo（lambda 列解析依赖），再断言 wrapper。 */
    @BeforeAll
    static void initTableInfoCache() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), InstrumentEntity.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), MarketBar.class);
    }

    private MarketBarMapper barMapper;
    private InstrumentMapper instrumentMapper;
    private MarketBarServiceImpl service;

    @BeforeEach
    void setUp() {
        barMapper = mock(MarketBarMapper.class);
        instrumentMapper = mock(InstrumentMapper.class);
        service = new MarketBarServiceImpl(barMapper, mock(Snowflake.class), instrumentMapper);
    }

    // ---- R3：keyword 代码 OR 名称 ----

    @Test
    void keywordBuildsCodeOrNameLikeWrapperWithOrSemantics() {
        when(instrumentMapper.selectList(any())).thenReturn(List.of(
            instrument(11L, "600000", "浦发银行", "CN_STOCK", "STOCK", "STOCK"),
            instrument(22L, "000001", "平安银行", "CN_STOCK", "STOCK", "STOCK")));
        stubBarPage(List.of(bar(1L, 11L)));

        service.queryBarPage(null, null, "银行", null, null, null, pageQuery());

        // OR 语义：代码与名称两列都参与 LIKE（模糊匹配由 wrapper 在 SQL 层完成）
        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<InstrumentEntity>> instCaptor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(instrumentMapper).selectList(instCaptor.capture());
        String sql = instCaptor.getValue().getSqlSegment();
        assertTrue(sql.contains("instrument_code"));
        assertTrue(sql.contains("instrument_name"));
        assertTrue(sql.contains(" OR "));
        assertTrue(instCaptor.getValue().getParamNameValuePairs().values().stream()
            .anyMatch(v -> v.toString().contains("银行"))); // like 会把参数包装为 %银行% 后入参表
        // SQL 命中的标的 ID 全部进入 bar 的 IN 过滤
        LambdaQueryWrapper<MarketBar> captured = captureWrapper();
        assertTrue(captured.getParamNameValuePairs().containsValue(11L));
        assertTrue(captured.getParamNameValuePairs().containsValue(22L));
    }

    @Test
    void keywordHitsNothingReturnsEmptyPageWithoutBarQuery() {
        when(instrumentMapper.selectList(any())).thenReturn(List.of());
        PageResult<MarketBarVo> result = service.queryBarPage(null, null, "不存在", null, null, null, pageQuery());
        assertTrue(result.getRows().isEmpty());
        assertEquals(0L, result.getTotal());
        verify(barMapper, never()).selectPage(any(), any());
    }

    @Test
    void blankKeywordAndNullDomainMeansNoInstrumentLookup() {
        stubBarPage(List.of(bar(1L, 11L)));
        service.queryBarPage(null, null, "  ", null, null, null, pageQuery());
        verify(instrumentMapper, never()).selectList(any());
        verify(barMapper).selectPage(any(), any());
    }

    // ---- R6：所属市场域筛选（与展示共用映射）----

    @Test
    void marketDomainFilterUsesSameMappingAsLabel() {
        when(instrumentMapper.selectList(any())).thenReturn(List.of(
            instrument(11L, "AAPL", "苹果", "US_STOCK", "STOCK", "STOCK"),
            instrument(22L, "600000", "浦发银行", "CN_STOCK", "STOCK", "STOCK")));
        stubBarPage(List.of(bar(1L, 22L)));

        // 选「股票」不得包含美股标的（市场优先规则）
        service.queryBarPage(null, null, null, MarketDomain.STOCK, null, null, pageQuery());
        LambdaQueryWrapper<MarketBar> captured = captureWrapper();
        assertTrue(captured.getParamNameValuePairs().containsValue(22L));
        assertFalse(captured.getParamNameValuePairs().containsValue(11L));

        // 选「美股」只含 US_STOCK
        reset(barMapper);
        stubBarPage(List.of(bar(1L, 11L)));
        service.queryBarPage(null, null, null, MarketDomain.US_STOCK, null, null, pageQuery());
        LambdaQueryWrapper<MarketBar> us = captureWrapper();
        assertTrue(us.getParamNameValuePairs().containsValue(11L));
        assertFalse(us.getParamNameValuePairs().containsValue(22L));
    }

    @Test
    void keywordAndMarketDomainCombineWithAnd() {
        // mock 模拟 keyword 的 SQL 命中（“苹果”→美股标的 33），服务层再按市场域收窄
        when(instrumentMapper.selectList(any())).thenReturn(List.of(
            instrument(33L, "AAPL", "苹果公司", "US_STOCK", "STOCK", "STOCK")));
        stubBarPage(List.of(bar(1L, 11L)));

        // keyword 命中 33 但市场域=股票 → 交集为空 → 空页且不查 bar
        PageResult<MarketBarVo> result = service.queryBarPage(null, null, "苹果", MarketDomain.STOCK, null, null, pageQuery());
        assertTrue(result.getRows().isEmpty());
        verify(barMapper, never()).selectPage(any(), any());
    }

    // ---- R1/R2：关联回填 ----

    @Test
    void fillsCodeNameAndMarketLabelWithMissingRowTolerated() {
        when(instrumentMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
            instrument(11L, "600000", "浦发银行", "CN_STOCK", "STOCK", "STOCK")));
        stubBarPage(List.of(bar(1L, 11L), bar(2L, 99L)));

        List<MarketBarVo> rows = List.copyOf(service.queryBarPage(null, null, null, null, null, null, pageQuery()).getRows());
        assertEquals(2, rows.size());
        // 关联命中：代码/名称/所属市场
        assertEquals("600000", rows.get(0).getInstrumentCode());
        assertEquals("浦发银行", rows.get(0).getInstrumentName());
        assertEquals("股票", rows.get(0).getMarketLabel());
        // 关联缺失（设计 §7-5）：三字段 null，行不丢
        assertNull(rows.get(1).getInstrumentCode());
        assertNull(rows.get(1).getInstrumentName());
        assertNull(rows.get(1).getMarketLabel());
    }

    @Test
    void detailAlsoFillsThreeFields() {
        MarketBar entity = bar(1L, 11L);
        when(barMapper.selectById(1L)).thenReturn(entity);
        when(instrumentMapper.selectBatchIds(anyCollection())).thenReturn(List.of(
            instrument(11L, "600000", "浦发银行", "CN_STOCK", "STOCK", "STOCK")));

        MarketBarVo vo = service.queryBarById(1L);
        assertEquals("600000", vo.getInstrumentCode());
        assertEquals("浦发银行", vo.getInstrumentName());
        assertEquals("股票", vo.getMarketLabel());
    }

    // ---- helpers ----

    private PageQuery pageQuery() {
        PageQuery pageQuery = mock(PageQuery.class);
        doReturn(new Page<>(1, 10)).when(pageQuery).build();
        return pageQuery;
    }

    private void stubBarPage(List<MarketBar> records) {
        Page<MarketBar> page = new Page<>(1, 10);
        page.setRecords(records);
        page.setTotal(records.size());
        when(barMapper.selectPage(any(), any())).thenReturn(page);
    }

    /**
     * 捕获 bar 查询 wrapper；先 getSqlSegment() 触发 MP 惰性参数格式化，之后参数表才可断言。
     */
    @SuppressWarnings("unchecked")
    private LambdaQueryWrapper<MarketBar> captureWrapper() {
        ArgumentCaptor<LambdaQueryWrapper<MarketBar>> captor = ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(barMapper).selectPage(any(), captor.capture());
        LambdaQueryWrapper<MarketBar> wrapper = captor.getValue();
        wrapper.getSqlSegment();
        return wrapper;
    }

    private InstrumentEntity instrument(Long id, String code, String name, String marketCode, String assetClass, String productType) {
        InstrumentEntity entity = new InstrumentEntity();
        entity.setId(id);
        entity.setInstrumentCode(code);
        entity.setInstrumentName(name);
        entity.setMarketCode(marketCode);
        entity.setAssetClass(assetClass);
        entity.setProductType(productType);
        return entity;
    }

    private MarketBar bar(Long id, Long instrumentId) {
        MarketBar bar = new MarketBar();
        bar.setId(id);
        bar.setInstrumentId(instrumentId);
        bar.setTimeframe("DAY");
        bar.setBarTime(LocalDateTime.of(2026, 11, 27, 0, 0));
        bar.setClosePrice(new BigDecimal("10.69"));
        return bar;
    }
}
