package com.quantpf.marketdata.collect;

import cn.hutool.core.lang.Snowflake;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 周/月线派生聚合服务（P6/P8，《过渡期免费数据源接入方案_详细设计》§3.6）。
 *
 * <p>输入：指定标的 + 来源 + 日期窗口内的日线（{@code timeframe='DAY'}）。
 * 输出：{@code WEEK}/{@code MONTH} 行，{@code source} 写成 {@code <来源>#DERIVED}，
 * {@code pit_version=ohlcv-calendar-v1}，从而与来源原生周/月线（若有）在库内可机器区分，
 * 不会被当成同一口径混用。</p>
 *
 * <p>幂等：按 (instrument_id, timeframe, bar_time) 查重；命中且内容一致则跳过；
 * 命中但内容不一致则按 repair 计数（仅当既有行自身也是 DERIVED 来源时才允许更新，
 * 避免覆盖来源原生周/月线）。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class BarAggregationService {

    /** 来源字段的派生后缀：`SINA#DERIVED`，与原生 `SINA` 明确区分。 */
    public static final String DERIVED_SUFFIX = "#DERIVED";

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final InstrumentMapper instrumentMapper;
    private final MarketBarMapper marketBarMapper;
    private final BarAggregator aggregator;
    private final Snowflake snowflake;

    /** 聚合结果。 */
    public record AggregateResult(String instrumentCode, String timeframe, String source,
                                  int dailyRows, int derivedRows, int inserted, int unchanged,
                                  int repaired, int skippedForeignSource,
                                  String minBarDate, String maxBarDate,
                                  String method, String aggregatorVersion) {
    }

    /**
     * 对一个标的的一个周期执行聚合。
     *
     * @param source    日线来源（如 SINA）；派生行的 source 会加 #DERIVED
     * @param timeframe WEEK 或 MONTH
     * @param begDate   yyyyMMdd 起（含）
     * @param endDate   yyyyMMdd 止（含）
     */
    public AggregateResult aggregate(String instrumentCode, String exchangeCode, String source,
                                     String timeframe, String begDate, String endDate) {
        BarAggregator.Period period = parsePeriod(timeframe);
        LocalDate beg = parseDate(begDate, "起始日期");
        LocalDate end = parseDate(endDate, "结束日期");
        if (beg.isAfter(end)) {
            throw new ServiceException("日期窗口非法：beg > end");
        }
        InstrumentEntity instrument = requireInstrument(instrumentCode, exchangeCode);

        List<MarketBar> daily = marketBarMapper.selectList(new LambdaQueryWrapper<MarketBar>()
            .eq(MarketBar::getInstrumentId, instrument.getId())
            .eq(MarketBar::getTimeframe, "DAY")
            .eq(MarketBar::getSource, source)
            .ge(MarketBar::getBarTime, beg.atStartOfDay())
            .le(MarketBar::getBarTime, end.atStartOfDay())
            .orderByAsc(MarketBar::getBarTime));
        if (daily.isEmpty()) {
            throw new ServiceException("窗口内无日线可聚合（标的=" + instrumentCode
                + " 来源=" + source + " 窗口=" + begDate + "~" + endDate + "）");
        }
        List<EastmoneyKlineAdapter.CanonicalBar> bars = new ArrayList<>(daily.size());
        List<BigDecimal> oi = new ArrayList<>(daily.size());
        for (MarketBar b : daily) {
            bars.add(new EastmoneyKlineAdapter.CanonicalBar(
                b.getBarTime().toLocalDate(),
                b.getOpenPrice(), b.getClosePrice(), b.getHighPrice(), b.getLowPrice(),
                b.getVolume(), b.getTurnover(), b.getTurnoverRate()));
            oi.add(b.getOpenInterest());
        }

        AggregatedBars agg = aggregator.aggregate(bars, oi, period);
        String derivedSource = source + DERIVED_SUFFIX;
        int inserted = 0, unchanged = 0, repaired = 0, foreign = 0;
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        for (int i = 0; i < agg.bars().size(); i++) {
            EastmoneyKlineAdapter.CanonicalBar cb = agg.bars().get(i);
            LocalDateTime barTime = cb.tradeDate().atStartOfDay();
            MarketBar existing = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
                .eq(MarketBar::getInstrumentId, instrument.getId())
                .eq(MarketBar::getTimeframe, timeframe)
                .eq(MarketBar::getBarTime, barTime));
            if (existing != null) {
                // 保护来源原生周/月线：只有当既有行本身也是派生来源时才允许按算法重算覆盖
                if (!derivedSource.equals(existing.getSource())) {
                    foreign++;
                    continue;
                }
                boolean same = eq(existing.getOpenPrice(), cb.open())
                    && eq(existing.getHighPrice(), cb.high())
                    && eq(existing.getLowPrice(), cb.low())
                    && eq(existing.getClosePrice(), cb.close())
                    && eq(existing.getVolume(), cb.volume())
                    && eq(existing.getTurnover(), cb.amount());
                if (same) {
                    unchanged++;
                    continue;
                }
                MarketBar patch = new MarketBar();
                patch.setId(existing.getId());
                patch.setOpenPrice(cb.open());
                patch.setHighPrice(cb.high());
                patch.setLowPrice(cb.low());
                patch.setClosePrice(cb.close());
                patch.setVolume(cb.volume());
                patch.setTurnover(cb.amount());
                patch.setTurnoverRate(cb.turnoverRate());
                patch.setOpenInterest(i < agg.openInterestEnd().size() ? agg.openInterestEnd().get(i) : null);
                marketBarMapper.updateById(patch);
                repaired++;
                continue;
            }
            MarketBar entity = new MarketBar();
            entity.setId(snowflake.nextId());
            entity.setInstrumentId(instrument.getId());
            entity.setTimeframe(timeframe);
            entity.setBarTime(barTime);
            entity.setOpenPrice(cb.open());
            entity.setHighPrice(cb.high());
            entity.setLowPrice(cb.low());
            entity.setClosePrice(cb.close());
            entity.setVolume(cb.volume());
            entity.setTurnover(cb.amount());
            entity.setTurnoverRate(cb.turnoverRate());
            entity.setOpenInterest(i < agg.openInterestEnd().size() ? agg.openInterestEnd().get(i) : null);
            entity.setSource(derivedSource);
            entity.setCreatedAt(nowUtc);
            entity.setAvailableAt(nowUtc);
            entity.setAdjustFlag("none");
            try {
                marketBarMapper.insert(entity);
                inserted++;
            } catch (org.springframework.dao.DuplicateKeyException ex) {
                unchanged++;
            }
        }
        String minD = agg.bars().isEmpty() ? null : agg.bars().get(0).tradeDate().toString();
        String maxD = agg.bars().isEmpty() ? null
            : agg.bars().get(agg.bars().size() - 1).tradeDate().toString();
        log.info("周期聚合完成 instrument={} timeframe={} daily={} derived={} inserted={} repaired={} unchanged={} foreign={}",
            instrumentCode, timeframe, daily.size(), agg.bars().size(), inserted, repaired, unchanged, foreign);
        return new AggregateResult(instrumentCode, timeframe, derivedSource, daily.size(), agg.bars().size(),
            inserted, unchanged, repaired, foreign, minD, maxD, agg.method(), agg.aggregatorVersion());
    }

    private static boolean eq(BigDecimal a, BigDecimal b) {
        if (a == null && b == null) {
            return true;
        }
        if (a == null || b == null) {
            return false;
        }
        return a.compareTo(b) == 0;
    }

    private BarAggregator.Period parsePeriod(String timeframe) {
        if ("WEEK".equals(timeframe)) {
            return BarAggregator.Period.WEEK;
        }
        if ("MONTH".equals(timeframe)) {
            return BarAggregator.Period.MONTH;
        }
        throw new ServiceException("派生周期仅支持 WEEK/MONTH：" + timeframe);
    }

    private InstrumentEntity requireInstrument(String instrumentCode, String exchangeCode) {
        if (instrumentCode == null || instrumentCode.isBlank()) {
            throw new ServiceException("instrumentCode 不能为空");
        }
        List<InstrumentEntity> hits = instrumentMapper.selectList(new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getInstrumentCode, instrumentCode)
            .eq(exchangeCode != null && !exchangeCode.isBlank(), InstrumentEntity::getExchangeCode, exchangeCode));
        if (hits.isEmpty()) {
            throw new ServiceException("标的未登记：" + instrumentCode);
        }
        if (hits.size() > 1) {
            throw new ServiceException("标的编码命中多条（请传 exchangeCode）：" + instrumentCode);
        }
        return hits.get(0);
    }

    private static LocalDate parseDate(String v, String label) {
        if (v == null || v.isBlank()) {
            throw new ServiceException(label + "不能为空（yyyyMMdd）");
        }
        try {
            return LocalDate.parse(v.trim(), YMD);
        } catch (RuntimeException ex) {
            throw new ServiceException(label + "格式非法（应为 yyyyMMdd）：" + v);
        }
    }

    /** 允许聚合的源周期集合（当前仅 DAY）。 */
    public static final Set<String> SUPPORTED_SOURCE_TIMEFRAMES = Set.of("DAY");
}
