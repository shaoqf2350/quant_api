package com.quantpf.web.controller;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.quantpf.domain.entity.DataCollectionTask;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DataSource;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.enums.CollectionTaskStatus;
import com.quantpf.domain.persistence.mapper.DataCollectionTaskMapper;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.DataSourceMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarAdjustedMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.marketdata.collect.EastmoneyKlineAdapter;
import com.quantpf.marketdata.collect.EastmoneyProperties;
import com.quantpf.marketdata.collect.KlineCollectResult;
import com.quantpf.marketdata.collect.KlineCollectionService;
import com.quantpf.marketdata.collect.SinaKlineAdapter;
import com.quantpf.marketdata.collect.SinaProperties;
import com.quantpf.marketdata.collect.TencentKlineAdapter;
import com.quantpf.marketdata.collect.TencentProperties;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.dromara.common.core.exception.ServiceException;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * K 线采集服务单测（薄链路）：来源/标的门禁、双来源单位口径、幂等跳过、
 * 非法 OHLC 拒绝、未来窗口拒绝、失败任务终态。不联网、不连库。
 */
class KlineCollectionServiceTest {

    @BeforeAll
    static void initTableInfoCache() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        MapperBuilderAssistant assistant = new MapperBuilderAssistant(configuration, "");
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DataSource.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, InstrumentEntity.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, MarketBar.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant,
            com.quantpf.domain.entity.MarketBarAdjusted.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DataCollectionTask.class);
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, DataRawSnapshot.class);
    }

    private EastmoneyKlineAdapter eastmoney;
    private SinaKlineAdapter sina;
    private TencentKlineAdapter tencent;
    private DataSourceMapper dataSourceMapper;
    private InstrumentMapper instrumentMapper;
    private MarketBarMapper marketBarMapper;
    private MarketBarAdjustedMapper marketBarAdjustedMapper;
    private DataCollectionTaskMapper collectionTaskMapper;
    private DataRawSnapshotMapper snapshotMapper;
    private KlineCollectionService service;

    @BeforeEach
    void setUp() {
        eastmoney = mock(EastmoneyKlineAdapter.class);
        sina = mock(SinaKlineAdapter.class);
        tencent = mock(TencentKlineAdapter.class);
        dataSourceMapper = mock(DataSourceMapper.class);
        instrumentMapper = mock(InstrumentMapper.class);
        marketBarMapper = mock(MarketBarMapper.class);
        marketBarAdjustedMapper = mock(MarketBarAdjustedMapper.class);
        collectionTaskMapper = mock(DataCollectionTaskMapper.class);
        snapshotMapper = mock(DataRawSnapshotMapper.class);
        Snowflake snowflake = mock(Snowflake.class);
        AtomicLong ids = new AtomicLong(9000L);
        when(snowflake.nextId()).thenAnswer(inv -> ids.incrementAndGet());
        service = new KlineCollectionService(eastmoney, sina, new EastmoneyProperties(), new SinaProperties(),
            tencent, new TencentProperties(),
            dataSourceMapper, instrumentMapper, marketBarMapper, marketBarAdjustedMapper,
            collectionTaskMapper, snapshotMapper, snowflake);
    }

    private void stubSource(String code) {
        DataSource source = new DataSource();
        source.setPkId(10L);
        source.setSourceCode(code);
        source.setStatus("ACTIVE");
        when(dataSourceMapper.selectOne(any())).thenReturn(source);
    }

    private void stubInstrument(String productType) {
        InstrumentEntity instrument = new InstrumentEntity();
        instrument.setId(11L);
        instrument.setInstrumentCode("600000");
        instrument.setExchangeCode("SSE");
        instrument.setProductType(productType);
        instrument.setStatus("ACTIVE");
        when(instrumentMapper.selectList(any())).thenReturn(List.of(instrument));
    }

    private EastmoneyKlineAdapter.CanonicalBar bar(String date, double open, double high, double low,
                                                   double close, double volume, Double amount) {
        return new EastmoneyKlineAdapter.CanonicalBar(LocalDate.parse(date),
            BigDecimal.valueOf(open), BigDecimal.valueOf(close), BigDecimal.valueOf(high),
            BigDecimal.valueOf(low), BigDecimal.valueOf(volume),
            amount == null ? null : BigDecimal.valueOf(amount), null);
    }

    // ---------- 东财：A 股手→股 ×100 ----------

    @Test
    @DisplayName("东财 A 股：3 根入库，手→股×100，任务 SUCCEEDED，快照落库")
    void eastmoneyStockConvertsLotToShare() {
        stubSource(KlineCollectionService.SOURCE_EASTMONEY);
        stubInstrument("STOCK");
        when(eastmoney.fetchKlines("1.600000", EastmoneyKlineAdapter.Klt.DAY, 0, "20261201", "20261203"))
            .thenReturn(new EastmoneyKlineAdapter.FetchOutcome("u", "{}",
                new EastmoneyKlineAdapter.ParsedKlines(List.of(
                    bar("2026-12-01", 10.0, 10.5, 9.9, 10.2, 1000, 1_000_000.0),
                    bar("2026-12-02", 10.2, 10.6, 10.1, 10.4, 2000, 2_000_000.0),
                    bar("2026-12-03", 10.4, 10.7, 10.3, 10.5, 3000, 3_000_000.0)), List.of())));
        when(marketBarMapper.selectCount(any())).thenReturn(0L);
        when(snapshotMapper.selectCount(any())).thenReturn(0L);

        KlineCollectResult r = service.collectEastmoney("600000", null, "1.600000", "DAY", 0, "20261201", "20261203");

        assertEquals(CollectionTaskStatus.SUCCEEDED.name(), r.status());
        assertEquals(3, r.inserted());
        assertEquals("A股手→股(×100)/成交额元→万元(÷10000)", r.unitPolicy());
        assertEquals("2026-12-01", r.minBarDate());
        assertEquals("2026-12-03", r.maxBarDate());
        assertNotNull(r.snapshotId());
        ArgumentCaptor<MarketBar> captor = ArgumentCaptor.forClass(MarketBar.class);
        verify(marketBarMapper, times(3)).insert(captor.capture());
        MarketBar first = captor.getAllValues().get(0);
        assertEquals("EASTMONEY", first.getSource());
        assertEquals("none", first.getAdjustFlag());
        assertEquals(0, BigDecimal.valueOf(100_000).compareTo(first.getVolume()), "1000 手 ×100 = 100000 股");
        assertEquals(LocalDate.of(2026, 12, 1).atStartOfDay(), first.getBarTime());
    }

    // ---------- 新浪：A 股不换算 ----------

    @Test
    @DisplayName("新浪 A 股：volume 已是股，不×100；无成交额/换手率时如实为空")
    void sinaStockKeepsShareUnit() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("STOCK");
        when(sina.fetch(SinaKlineAdapter.Kind.STOCK_DAILY, "sh600000", "20261201", "20261203", 1023))
            .thenReturn(new SinaKlineAdapter.FetchOutcome("u", "[]",
                new SinaKlineAdapter.ParsedSina(List.of(
                    bar("2026-12-01", 10.0, 10.5, 9.9, 10.2, 20_026_161, null)), List.of(), List.of(), List.of())));
        when(marketBarMapper.selectCount(any())).thenReturn(0L);
        when(snapshotMapper.selectCount(any())).thenReturn(0L);

        KlineCollectResult r = service.collectSina("600000", null, "sh600000", "DAY", "20261201", "20261203", 1023);

        assertEquals(1, r.inserted());
        assertEquals("A股股(不换算)/成交额万元/无", r.unitPolicy());
        ArgumentCaptor<MarketBar> captor = ArgumentCaptor.forClass(MarketBar.class);
        verify(marketBarMapper).insert(captor.capture());
        MarketBar row = captor.getValue();
        assertEquals("SINA", row.getSource());
        assertEquals(0, BigDecimal.valueOf(20_026_161).compareTo(row.getVolume()), "新浪已是股，不再 ×100");
        assertEquals(null, row.getTurnover(), "新浪 A 股无成交额，不得填 0");
        assertEquals(null, row.getTurnoverRate());
    }

    // ---------- 新浪：期货持仓量/结算价 ----------

    @Test
    @DisplayName("新浪期货主连：持仓量入库，成交量按手不换算")
    void sinaFuturesStoresOpenInterest() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("FUTURE");
        when(sina.fetch(SinaKlineAdapter.Kind.FUTURE_DAILY, "RB0", "20261201", "20261203", 1023))
            .thenReturn(new SinaKlineAdapter.FetchOutcome("u", "[]",
                new SinaKlineAdapter.ParsedSina(List.of(
                    bar("2026-12-01", 3000, 3050, 2990, 3040, 1_212_122, null)),
                    List.of(), List.of(BigDecimal.valueOf(3_649_811)), List.of(BigDecimal.valueOf(3_635)))));
        when(marketBarMapper.selectCount(any())).thenReturn(0L);
        when(snapshotMapper.selectCount(any())).thenReturn(0L);

        KlineCollectResult r = service.collectSina("RB9999", null, "RB0", "DAY", "20261201", "20261203", 1023);

        assertEquals(1, r.inserted());
        assertEquals("期货手(不换算)/成交额万元/无", r.unitPolicy());
        ArgumentCaptor<MarketBar> captor = ArgumentCaptor.forClass(MarketBar.class);
        verify(marketBarMapper).insert(captor.capture());
        assertEquals(0, BigDecimal.valueOf(1_212_122).compareTo(captor.getValue().getVolume()));
        assertEquals(0, BigDecimal.valueOf(3_649_811).compareTo(captor.getValue().getOpenInterest()));
    }

    // ---------- 幂等 / 校验 / 门禁 / 异常 ----------

    @Test
    @DisplayName("幂等：同键已存在且无空缺可补 → 跳过，快照命中不重复插入")
    void skipsExistingBarsWithNoGapToFill() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("STOCK");
        when(sina.fetch(any(), any(), any(), any(), anyInt())).thenReturn(new SinaKlineAdapter.FetchOutcome("u", "[]",
            new SinaKlineAdapter.ParsedSina(List.of(
                bar("2026-12-01", 10.0, 10.5, 9.9, 10.2, 1000, null)), List.of(), List.of(), List.of())));
        MarketBar existed = new MarketBar();
        existed.setId(77L);
        existed.setOpenInterest(BigDecimal.ONE);
        existed.setSettlementPrice(BigDecimal.ONE);
        when(marketBarMapper.selectOne(any())).thenReturn(existed);
        when(marketBarMapper.selectCount(any())).thenReturn(1L);
        when(snapshotMapper.selectCount(any())).thenReturn(1L);

        KlineCollectResult r = service.collectSina("600000", null, "sh600000", "DAY", "20261201", "20261201", 1023);

        assertEquals(0, r.inserted());
        assertEquals(1, r.skippedDuplicates());
        assertTrue(r.snapshotSkipped());
        verify(marketBarMapper, never()).insert(any(MarketBar.class));
        verify(marketBarMapper, never()).updateById(any(MarketBar.class));
        verify(snapshotMapper, never()).insert(any(DataRawSnapshot.class));
    }

    @Test
    @DisplayName("REPAIR：已存在行缺持仓量/结算价 → 只补空字段，不改 OHLC 与成交量")
    void repairsMissingFieldsOnExistingBar() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("FUTURE");
        when(sina.fetch(any(), any(), any(), any(), anyInt())).thenReturn(new SinaKlineAdapter.FetchOutcome("u", "[]",
            new SinaKlineAdapter.ParsedSina(List.of(
                bar("2026-12-01", 3000, 3050, 2990, 3040, 1_212_122, null)),
                List.of(), List.of(BigDecimal.valueOf(3_649_811)), List.of(BigDecimal.valueOf(3_635)))));
        MarketBar existed = new MarketBar();
        existed.setId(88L);
        existed.setOpenInterest(null);
        existed.setSettlementPrice(null);
        when(marketBarMapper.selectOne(any())).thenReturn(existed);
        when(marketBarMapper.selectCount(any())).thenReturn(1L);
        when(snapshotMapper.selectCount(any())).thenReturn(1L);

        KlineCollectResult r = service.collectSina("RB9999", null, "RB0", "DAY", "20261201", "20261201", 1023);

        assertEquals(0, r.inserted(), "已存在不新增行");
        assertEquals(1, r.repaired(), "补空字段计为 repaired");
        ArgumentCaptor<MarketBar> captor = ArgumentCaptor.forClass(MarketBar.class);
        verify(marketBarMapper).updateById(captor.capture());
        MarketBar patch = captor.getValue();
        assertEquals(88L, patch.getId());
        assertEquals(0, BigDecimal.valueOf(3_649_811).compareTo(patch.getOpenInterest()));
        assertEquals(0, BigDecimal.valueOf(3_635).compareTo(patch.getSettlementPrice()));
        assertEquals(null, patch.getClosePrice(), "不得改写既有 OHLC");
        assertEquals(null, patch.getVolume(), "不得改写既有成交量");
        verify(marketBarMapper, never()).insert(any(MarketBar.class));
    }

    @Test
    @DisplayName("非法 OHLC（high<low）：拒绝入库并 PARTIAL_SUCCESS")
    void rejectsInvalidOhlc() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("STOCK");
        when(sina.fetch(any(), any(), any(), any(), anyInt())).thenReturn(new SinaKlineAdapter.FetchOutcome("u", "[]",
            new SinaKlineAdapter.ParsedSina(List.of(
                bar("2026-12-01", 10.0, 9.0, 9.5, 10.2, 1000, null)), List.of(), List.of(), List.of())));
        when(marketBarMapper.selectCount(any())).thenReturn(0L);
        when(snapshotMapper.selectCount(any())).thenReturn(0L);

        KlineCollectResult r = service.collectSina("600000", null, "sh600000", "DAY", "20261201", "20261201", 1023);

        assertEquals(0, r.inserted());
        assertEquals(1, r.invalidRejected());
        assertEquals(CollectionTaskStatus.PARTIAL_SUCCESS.name(), r.status());
        verify(marketBarMapper, never()).insert(any(MarketBar.class));
    }

    @Test
    @DisplayName("标的未登记：拒绝且不创建采集任务")
    void rejectsUnknownInstrument() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        when(instrumentMapper.selectList(any())).thenReturn(List.of());
        ServiceException ex = assertThrows(ServiceException.class,
            () -> service.collectSina("999999", null, "sh999999", "DAY", "20261201", "20261202", 1023));
        assertTrue(ex.getMessage().contains("标的未登记"));
        verify(collectionTaskMapper, never()).insert(any(DataCollectionTask.class));
    }

    @Test
    @DisplayName("来源未登记：拒绝采集")
    void rejectsUnregisteredSource() {
        when(dataSourceMapper.selectOne(any())).thenReturn(null);
        ServiceException ex = assertThrows(ServiceException.class,
            () -> service.collectSina("600000", null, "sh600000", "DAY", "20261201", "20261202", 1023));
        assertTrue(ex.getMessage().contains("SINA"));
    }

    @Test
    @DisplayName("结束日期晚于今天：禁止未来窗口")
    void rejectsFutureWindow() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("STOCK");
        ServiceException ex = assertThrows(ServiceException.class,
            () -> service.collectSina("600000", null, "sh600000", "DAY", "20261201", "29991231", 1023));
        assertTrue(ex.getMessage().contains("未来窗口"));
    }

    @Test
    @DisplayName("适配器异常：任务置 FAILED 并上抛")
    void marksTaskFailedOnAdapterError() {
        stubSource(KlineCollectionService.SOURCE_SINA);
        stubInstrument("STOCK");
        when(sina.fetch(any(), any(), any(), any(), anyInt()))
            .thenThrow(new IllegalStateException("SINA HTTP 403"));
        ServiceException ex = assertThrows(ServiceException.class,
            () -> service.collectSina("600000", null, "sh600000", "DAY", "20261201", "20261202", 1023));
        assertTrue(ex.getMessage().contains("403"));
        ArgumentCaptor<DataCollectionTask> captor = ArgumentCaptor.forClass(DataCollectionTask.class);
        verify(collectionTaskMapper, times(2)).updateById(captor.capture());
        assertEquals(CollectionTaskStatus.FAILED.name(), captor.getAllValues().get(1).getStatus());
        assertEquals("IllegalStateException", captor.getAllValues().get(1).getErrorCode());
    }
}
