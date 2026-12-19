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
import java.util.Map;

/**
 * 加权线（8888）合成服务：交易所全合约行情 → 持仓量加权 → 写入该品种 8888 标的的日线。
 *
 * <p><b>授权与边界</b>（用户 2026-12-13）：加权原则上由外部平台提供，本系统不计算；
 * 但经查证所有平台均不提供可下载的加权序列，而交易所官网提供全合约日行情，
 * 故按「算法公开、结果可复算、可与第二数据源交叉校验」三个条件获得授权实施。</p>
 *
 * <p><b>落库口径</b>：</p>
 * <ul>
 *   <li>目标标的：{@code <品种>8888}（如 RB8888），须已登记在 {@code quantpf_instrument}；</li>
 *   <li>{@code source = DERIVED_WEIGHTED}，与主连({@code SINA} 等原生来源)明确区分；</li>
 *   <li>{@code pit_version = weighted-oi-v1}，算法口径变更必须递增；</li>
 *   <li>{@code adjust_flag = none}（加权序列本身不复权）；</li>
 *   <li>成交量/持仓量/成交额按「线性加总」写入；成交额即为**全系统统一口径「万元」**，
 *       不做任何单位换算（交易所原生万元；东财源已在采集入口统一 ÷10000）。</li>
 * </ul>
 *
 * <p><b>幂等</b>：按 {@code (instrument_id, timeframe, bar_time)} 查重。
 * 命中且已是 {@code DERIVED_WEIGHTED} 且四价一致 → 跳过；
 * 命中且不一致 → 覆盖（派生数据以最新算法为准，这是与原生数据的关键区别：
 * 原生数据只补空，派生数据可重算）；命中但是**原生来源** → 拒绝覆盖并计数。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WeightedIndexService {

    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final ExchangeDailyAdapter exchangeAdapter;
    private final SinaContractAdapter sinaContractAdapter;
    private final WeightedIndexCalculator calculator;
    private final ExchangeProperties exchangeProps;
    private final InstrumentMapper instrumentMapper;
    private final MarketBarMapper marketBarMapper;
    private final Snowflake snowflake;

    /** 合成结果。 */
    public record RebuildResult(String productCode, String instrumentCode, String timeframe,
                                String tradeDate, int usedContracts, int excludedContracts,
                                String minContract, String maxContract,
                                BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
                                BigDecimal volume, BigDecimal openInterest, BigDecimal turnover,
                                String writeAction, String algorithmVersion, String source,
                                String minContractNote) {
    }

    /**
     * 对单个品种、单个交易日执行加权合成并落库。
     *
     * @param productCode 品种代码（如 RB；大小写不敏感）
     * @param tradeDate   yyyyMMdd
     */
    public RebuildResult rebuild(String productCode, String tradeDate) {
        if (productCode == null || productCode.isBlank()) {
            throw new ServiceException("品种代码不能为空");
        }
        String product = productCode.trim().toUpperCase();
        LocalDate date = parseDate(tradeDate);
        String venueCode = exchangeProps.getProductExchange().get(product);
        if (venueCode == null) {
            throw new ServiceException("品种未配置交易所映射：" + product
                + "（请在 quantpf.marketdata.exchange.product-exchange 中补充）");
        }
        ExchangeDailyAdapter.Venue venue;
        try {
            venue = ExchangeDailyAdapter.Venue.valueOf(venueCode);
        } catch (IllegalArgumentException ex) {
            throw new ServiceException("交易所代码非法：" + venueCode);
        }
        // 目标 8888 标的必须已登记，不自动创建（与采集链路同约定）
        InstrumentEntity target = requireWeightedInstrument(product);

        ExchangeDailyAdapter.FetchOutcome fetched = exchangeAdapter.fetch(venue, date);
        Map<String, List<ExchangeDailyAdapter.ContractQuote>> grouped =
            ExchangeDailyAdapter.groupByProduct(fetched.quotes());
        List<ExchangeDailyAdapter.ContractQuote> quotes = grouped.get(product);
        if (quotes == null || quotes.isEmpty()) {
            throw new ServiceException("该交易日在 " + venue + " 无品种 " + product
                + " 的合约行情（可能非交易日或该品种不在该所）");
        }
        WeightedIndexCalculator.WeightedQuote wq = calculator.compute(product, quotes);
        if (wq == null) {
            throw new ServiceException("无有效合约可加权（全部持仓量为0或价格缺失）：" + product
                + " @" + tradeDate);
        }

        LocalDateTime barTime = date.atStartOfDay();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        MarketBar existing = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
            .eq(MarketBar::getInstrumentId, target.getId())
            .eq(MarketBar::getTimeframe, "DAY")
            .eq(MarketBar::getBarTime, barTime));
        String action;
        if (existing == null) {
            marketBarMapper.insert(buildEntity(target.getId(), barTime, nowUtc, wq, quotes.size()));
            action = "INSERTED";
        } else if (!WeightedIndexCalculator.SOURCE.equals(existing.getSource())) {
            // 保护原生来源：如该 8888 标的已有平台原生加权数据，不得被本系统合成值覆盖
            throw new ServiceException("目标标的当日已有原生来源数据（source=" + existing.getSource()
                + "），拒绝用合成值覆盖；如确需以合成值为准，请先清理该行");
        } else if (samePrices(existing, wq)) {
            action = "UNCHANGED";
        } else {
            MarketBar patch = new MarketBar();
            patch.setId(existing.getId());
            patch.setOpenPrice(wq.open());
            patch.setHighPrice(wq.high());
            patch.setLowPrice(wq.low());
            patch.setClosePrice(wq.close());
            patch.setVolume(wq.volume());
            patch.setOpenInterest(wq.openInterest());
            patch.setTurnover(wq.turnover());
            marketBarMapper.updateById(patch);
            action = "REBUILT";
        }
        log.info("加权合成完成 product={} date={} contracts={} close={} action={}",
            product, tradeDate, wq.usedCount(), wq.close(), action);
        return new RebuildResult(product, target.getInstrumentCode(), "DAY", date.format(YMD_DASH),
            wq.usedCount(), wq.excludedCount(), wq.minContract(), wq.maxContract(),
            wq.open(), wq.high(), wq.low(), wq.close(), wq.volume(), wq.openInterest(), wq.turnover(),
            action, WeightedIndexCalculator.VERSION, WeightedIndexCalculator.SOURCE,
            "成交额：万元（系统统一口径，无换算）；成交量与持仓量为手");
    }

    /**
     * 批量重算：对给定品种在日期区间内逐交易日合成。
     *
     * <p>逐日抓取交易所快照，遇非交易日（交易所无数据）**跳过并计数**，不视为失败。
     * 限速由 {@link ExchangeDailyAdapter} 统一控制。</p>
     */
    public BatchResult rebuildRange(String productCode, String begDate, String endDate) {
        LocalDate beg = parseDate(begDate);
        LocalDate end = parseDate(endDate);
        if (beg.isAfter(end)) {
            throw new ServiceException("日期窗口非法：beg > end");
        }
        int inserted = 0, rebuilt = 0, unchanged = 0, noData = 0, failed = 0;
        List<String> failedDates = new ArrayList<>();
        List<RebuildResult> results = new ArrayList<>();
        for (LocalDate d = beg; !d.isAfter(end); d = d.plusDays(1)) {
            // 仅工作日尝试（法定节假日由交易所无数据自然过滤）
            if (d.getDayOfWeek().getValue() >= 6) {
                continue;
            }
            try {
                RebuildResult r = rebuild(productCode, d.format(YMD));
                results.add(r);
                switch (r.writeAction()) {
                    case "INSERTED" -> inserted++;
                    case "REBUILT" -> rebuilt++;
                    default -> unchanged++;
                }
            } catch (RuntimeException ex) {
                // 逐日抓取会大量遇到「非交易日/交易所未发布/单日 301」等**预期内**情况，
                // 不能让它把整个批量请求打成 500——按原因分类计数，其余记入 failedDetails。
                String msg = ex.getMessage() == null ? "" : ex.getMessage();
                boolean expected = msg.contains("无品种") || msg.contains("无有效合约")
                    || msg.contains("无合约数据") || msg.contains("可能非交易日")
                    || msg.contains("尚未发布") || msg.contains("HTTP 301")
                    || msg.contains("HTTP 404") || msg.contains("HTTP 403")
                    || msg.contains("HTTP 500");
                if (expected) {
                    noData++;
                } else {
                    failed++;
                    failedDates.add(d + ":" + ex.getClass().getSimpleName() + ":" + msg);
                }
            }
        }
        log.info("加权批量重算 product={} {}~{} inserted={} rebuilt={} unchanged={} noData={} failed={}",
            productCode, begDate, endDate, inserted, rebuilt, unchanged, noData, failed);
        return new BatchResult(productCode == null ? null : productCode.trim().toUpperCase(),
            beg.format(YMD_DASH), end.format(YMD_DASH), inserted, rebuilt, unchanged, noData, failed,
            failedDates, WeightedIndexCalculator.VERSION);
    }

    /** 批量重算结果。 */
    public record BatchResult(String productCode, String begDate, String endDate, int inserted,
                              int rebuilt, int unchanged, int noTradingDay, int failed,
                              List<String> failedDetails, String algorithmVersion) {
    }

    /**
     * 用「新浪单合约」路径合成区间加权序列（交易所快照不可用时的兜底）。
     *
     * <p>适用场景：大商所官网反爬且东财只留近期数据（如豆粕 M）。
     * 思路相反——不再逐日抓全市场快照，而是把该品种**每个历史合约的整段日线**各抓一次，
     * 本地按交易日做横截面，再逐日加权。请求数从「天数」降到「合约数」，快一个数量级。</p>
     *
     * <p>交叉验证依据：2026-12-11 实测，用本路径（新浪 8 张真实合约）与
     * 东财 datacenter 同一批合约各自加权，收盘价 <b>完全相同</b>（相对误差 0），
     * 已固化为单测 {@code WeightedCrossSourceTest}。</p>
     */
    public BatchResult rebuildRangeFromSinaContracts(String productCode, String begDate, String endDate) {
        String product = productCode == null ? "" : productCode.trim().toUpperCase();
        if (product.isEmpty()) {
            throw new ServiceException("品种代码不能为空");
        }
        LocalDate beg = parseDate(begDate);
        LocalDate end = parseDate(endDate);
        if (beg.isAfter(end)) {
            throw new ServiceException("日期窗口非法：beg > end");
        }
        InstrumentEntity target = requireWeightedInstrument(product);

        // 合约年份范围：从起始年-1（合约提前一年挂牌）到结束年+1（远月合约已挂牌）
        SinaContractAdapter.FetchOutcome fetched =
            sinaContractAdapter.fetchProductContracts(product, beg.getYear() - 1, end.getYear() + 1);
        Map<LocalDate, List<ExchangeDailyAdapter.ContractQuote>> sections =
            sinaContractAdapter.toCrossSections(fetched);

        int inserted = 0, rebuilt = 0, unchanged = 0, noData = 0, failed = 0;
        List<String> failedDetails = new ArrayList<>();
        LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
        int tradingDays = 0;
        for (Map.Entry<LocalDate, List<ExchangeDailyAdapter.ContractQuote>> e : sections.entrySet()) {
            LocalDate d = e.getKey();
            if (d.isBefore(beg) || d.isAfter(end)) {
                continue;
            }
            WeightedIndexCalculator.WeightedQuote wq = calculator.compute(product, e.getValue());
            if (wq == null) {
                noData++;
                continue;
            }
            tradingDays++;
            try {
                LocalDateTime barTime = d.atStartOfDay();
                MarketBar existing = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
                    .eq(MarketBar::getInstrumentId, target.getId())
                    .eq(MarketBar::getTimeframe, "DAY")
                    .eq(MarketBar::getBarTime, barTime));
                if (existing == null) {
                    marketBarMapper.insert(buildEntity(target.getId(), barTime, nowUtc, wq,
                        e.getValue().size()));
                    inserted++;
                } else if (!WeightedIndexCalculator.SOURCE.equals(existing.getSource())) {
                    failed++;
                    failedDetails.add(d + ":已有原生来源(" + existing.getSource() + ")，拒绝覆盖");
                } else if (samePrices(existing, wq)) {
                    unchanged++;
                } else {
                    MarketBar patch = new MarketBar();
                    patch.setId(existing.getId());
                    patch.setOpenPrice(wq.open());
                    patch.setHighPrice(wq.high());
                    patch.setLowPrice(wq.low());
                    patch.setClosePrice(wq.close());
                    patch.setVolume(wq.volume());
                    patch.setOpenInterest(wq.openInterest());
                    patch.setTurnover(wq.turnover());
                    marketBarMapper.updateById(patch);
                    rebuilt++;
                }
            } catch (RuntimeException ex) {
                failed++;
                failedDetails.add(d + ":" + ex.getClass().getSimpleName());
            }
        }
        log.info("新浪单合约加权合成 product={} {}~{} 合约数={} 交易日={} inserted={} rebuilt={} unchanged={} noData={} failed={}",
            product, begDate, endDate, fetched.usableContracts(), tradingDays, inserted, rebuilt, unchanged,
            noData, failed);
        return new BatchResult(product, beg.format(YMD_DASH), end.format(YMD_DASH), inserted, rebuilt,
            unchanged, noData, failed, failedDetails, WeightedIndexCalculator.VERSION);
    }

    private MarketBar buildEntity(Long instrumentId, LocalDateTime barTime, LocalDateTime nowUtc,
                                  WeightedIndexCalculator.WeightedQuote wq, int totalContracts) {
        MarketBar e = new MarketBar();
        e.setId(snowflake.nextId());
        e.setInstrumentId(instrumentId);
        e.setTimeframe("DAY");
        e.setBarTime(barTime);
        e.setOpenPrice(wq.open());
        e.setHighPrice(wq.high());
        e.setLowPrice(wq.low());
        e.setClosePrice(wq.close());
        e.setVolume(wq.volume());
        e.setOpenInterest(wq.openInterest());
        e.setTurnover(wq.turnover());
        e.setSource(WeightedIndexCalculator.SOURCE);
        e.setPitVersion(WeightedIndexCalculator.VERSION);
        e.setAdjustFlag("none");
        e.setAvailableAt(nowUtc);
        e.setCreatedAt(nowUtc);
        return e;
    }

    private static boolean samePrices(MarketBar e, WeightedIndexCalculator.WeightedQuote wq) {
        return eq(e.getOpenPrice(), wq.open()) && eq(e.getHighPrice(), wq.high())
            && eq(e.getLowPrice(), wq.low()) && eq(e.getClosePrice(), wq.close());
    }

    private static boolean eq(BigDecimal a, BigDecimal b) {
        if (a == null || b == null) {
            return a == b;
        }
        return a.compareTo(b) == 0;
    }

    private InstrumentEntity requireWeightedInstrument(String product) {
        String code = product + KlineCollectionService.SUFFIX_WEIGHTED;
        List<InstrumentEntity> hits = instrumentMapper.selectList(new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getInstrumentCode, code));
        if (hits.isEmpty()) {
            throw new ServiceException("加权标的未登记：" + code + "（请先在 quantpf_instrument 登记）");
        }
        return hits.get(0);
    }

    private static LocalDate parseDate(String v) {
        if (v == null || v.isBlank()) {
            throw new ServiceException("交易日期不能为空（yyyyMMdd）");
        }
        try {
            return LocalDate.parse(v.trim(), YMD);
        } catch (RuntimeException ex) {
            throw new ServiceException("日期格式非法（应为 yyyyMMdd）：" + v);
        }
    }
}
