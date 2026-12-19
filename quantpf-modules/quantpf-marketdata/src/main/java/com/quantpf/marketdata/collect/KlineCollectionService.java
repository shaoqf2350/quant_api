package com.quantpf.marketdata.collect;

import cn.hutool.core.lang.Snowflake;
import cn.hutool.crypto.digest.DigestUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.DataCollectionTask;
import com.quantpf.domain.entity.DataRawSnapshot;
import com.quantpf.domain.entity.DataSource;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.entity.MarketBarAdjusted;
import com.quantpf.domain.enums.CollectionTaskStatus;
import com.quantpf.domain.persistence.mapper.DataCollectionTaskMapper;
import com.quantpf.domain.persistence.mapper.DataRawSnapshotMapper;
import com.quantpf.domain.persistence.mapper.DataSourceMapper;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarAdjustedMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.exception.ServiceException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * K 线数据源采集服务（薄链路，《过渡期免费数据源接入方案_详细设计》§3/§5）。
 *
 * <p>支持两个过渡期来源，共用同一套「门禁 → 任务 → 原始快照 → 校验 → 单位换算 → 幂等落库」管道：</p>
 * <ul>
 *   <li>{@code EASTMONEY}：push2his K 线接口，A 股 {@code volume} 为「手」需 ×100，
 *       提供换手率；2026-12-12 本机网络层阻断时不可用。</li>
 *   <li>{@code SINA}：期货主连日线（{@code 品种+0}，含持仓量与结算价）与 A 股日线
 *       （{@code volume} 已是「股」，<b>不换算</b>，无成交额/换手率）。</li>
 * </ul>
 *
 * <p>薄链路口径：单来源写现有 {@code quantpf_market_bar}（唯一键幂等跳过）；
 * 过渡数据 {@code source=<来源码>}、快照 {@code authorizationStatus=PENDING}，未授权不得对 TA 外发；
 * 标的不自动创建。跨来源同一标的同一周期同一时间会命中唯一键被跳过——这是多来源版本表
 * （P2）落定前的**已知限制**，采集结果中明确返回 skipped 计数。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KlineCollectionService {

    public static final String SOURCE_EASTMONEY = "EASTMONEY";
    public static final String SOURCE_SINA = "SINA";
    public static final String SOURCE_TENCENT = "TENCENT";

    /** 期货主连/加权在 quantpf_instrument 中的代码后缀约定（文华风格，仅作内部身份）。 */
    public static final String SUFFIX_MAIN = "9999";
    public static final String SUFFIX_WEIGHTED = "8888";

    private static final String MARKET_ZONE = "Asia/Shanghai";
    private static final DateTimeFormatter YMD = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter YMD_DASH = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final Set<String> ALLOWED_SOURCE_STATUS = Set.of("ACTIVE", "EXPIRING", "DEGRADED");

    /** 可断点续跑的任务状态（P3）：失败/部分成功/重试中，才有「从未完成处接着跑」的意义。 */
    private static final Set<String> RESUMABLE_STATUS = Set.of("FAILED", "PARTIAL_SUCCESS", "RETRYING");

    private final EastmoneyKlineAdapter eastmoneyAdapter;
    private final SinaKlineAdapter sinaAdapter;
    private final EastmoneyProperties eastmoneyProps;
    private final SinaProperties sinaProps;
    private final TencentKlineAdapter tencentAdapter;
    private final TencentProperties tencentProps;
    private final DataSourceMapper dataSourceMapper;
    private final InstrumentMapper instrumentMapper;
    private final MarketBarMapper marketBarMapper;
    private final MarketBarAdjustedMapper marketBarAdjustedMapper;
    private final DataCollectionTaskMapper collectionTaskMapper;
    private final DataRawSnapshotMapper snapshotMapper;
    private final Snowflake snowflake;

    private final JsonMapper json = JsonMapper.builder().build();

    /** 来源单位策略（决定是否换算与可提供字段）。 */
    private record SourcePolicy(String source, String unitPolicy, boolean stockVolumeTimes100) {
    }

    /**
     * 东财采集（保留：网络恢复后可用）。
     */
    public KlineCollectResult collectEastmoney(String instrumentCode, String exchangeCode, String secid,
                                               String timeframe, int adjust, String begDate, String endDate) {
        if (!eastmoneyProps.isEnabled()) {
            throw new ServiceException("东财采集未启用（quantpf.marketdata.eastmoney.enabled=false）");
        }
        Context ctx = prepare(SOURCE_EASTMONEY, instrumentCode, exchangeCode, timeframe, adjust, begDate, endDate,
            new SourcePolicy(SOURCE_EASTMONEY, "待定(按产品类型)", true));
        EastmoneyKlineAdapter.Klt klt = EastmoneyKlineAdapter.Klt.ofTimeframe(timeframe);
        return run(ctx, () -> {
            EastmoneyKlineAdapter.FetchOutcome out =
                eastmoneyAdapter.fetchKlines(secid, klt, adjust, ctx.begDate, ctx.endDate);
            List<Row> rows = new ArrayList<>();
            for (EastmoneyKlineAdapter.CanonicalBar b : out.parsed().bars()) {
                rows.add(new Row(b, null, null));
            }
            return new Fetched(out.url(), out.raw(), rows, out.parsed().futureBars().size(), secid);
        });
    }

    /**
     * 新浪采集：期货用「品种代码+0」主连口径；A 股用 sh/sz 前缀。
     *
     * @param symbol 新浪 symbol（RB0 / AU0 / sh600000 …）
     */
    public KlineCollectResult collectSina(String instrumentCode, String exchangeCode, String symbol,
                                          String timeframe, String begDate, String endDate, int dataLen) {
        if (!sinaProps.isEnabled()) {
            throw new ServiceException("新浪采集未启用（quantpf.marketdata.sina.enabled=false）");
        }
        Context ctx = prepare(SOURCE_SINA, instrumentCode, exchangeCode, timeframe, 0, begDate, endDate,
            new SourcePolicy(SOURCE_SINA, "按产品类型", false));
        SinaKlineAdapter.Kind kind = "FUTURE".equals(ctx.instrument.getProductType())
            ? SinaKlineAdapter.Kind.FUTURE_DAILY : SinaKlineAdapter.Kind.STOCK_DAILY;
        return run(ctx, () -> {
            SinaKlineAdapter.FetchOutcome out =
                sinaAdapter.fetch(kind, symbol, begDate, endDate, dataLen);
            List<Row> rows = new ArrayList<>();
            List<EastmoneyKlineAdapter.CanonicalBar> bars = out.parsed().bars();
            List<BigDecimal> oi = out.parsed().openInterest();
            List<BigDecimal> settle = out.parsed().settlementPrice();
            for (int i = 0; i < bars.size(); i++) {
                rows.add(new Row(bars.get(i),
                    i < oi.size() ? oi.get(i) : null,
                    i < settle.size() ? settle.get(i) : null));
            }
            return new Fetched(out.url(), out.raw(), rows, out.parsed().futureBars().size(), symbol);
        });
    }

    /**
     * 腾讯采集（A 股前/后复权补充源）：补新浪缺失的复权口径。
     *
     * <p>单位：腾讯成交量是**手**，A 股落库按股 → ×100（与东财一致，与新浪不同）。
     * 腾讯不返回成交额/换手率，落库留 null，不填 0。</p>
     *
     * @param symbol 腾讯 symbol（sh600000 / sz000333）
     * @param adjustFlag none/qfq/hfq
     */
    public KlineCollectResult collectTencent(String instrumentCode, String exchangeCode, String symbol,
                                             String timeframe, String adjustFlag, String begDate,
                                             String endDate, int count) {
        if (!tencentProps.isEnabled()) {
            throw new ServiceException("腾讯补充源未启用（quantpf.marketdata.tencent.enabled=false）");
        }
        TencentKlineAdapter.Fq fq = TencentKlineAdapter.Fq.ofAdjustFlag(adjustFlag);
        int adjustCode = fq == TencentKlineAdapter.Fq.QFQ ? 1 : fq == TencentKlineAdapter.Fq.HFQ ? 2 : 0;
        Context ctx = prepare(SOURCE_TENCENT, instrumentCode, exchangeCode, timeframe, adjustCode,
            begDate, endDate, new SourcePolicy(SOURCE_TENCENT, "按产品类型", true));
        return run(ctx, () -> {
            TencentKlineAdapter.FetchOutcome out =
                tencentAdapter.fetch(symbol, begDate, endDate, count, fq);
            List<Row> rows = new ArrayList<>();
            for (EastmoneyKlineAdapter.CanonicalBar b : out.parsed().bars()) {
                rows.add(new Row(b, null, null));
            }
            return new Fetched(out.url(), out.raw(), rows, out.parsed().futureBars().size(), symbol);
        });
    }

    // ------------------------------------------------------------------

    /**
     * 断点续跑：从任务**已成功落库的最后一根 K 线之后**继续采集（P3）。
     *
     * <p>设计要点：</p>
     * <ul>
     *   <li>窗口依据 {@link KlineResumePlanner} 从 {@code success_scope.coverage} 推出，
     *       不重复拉已成功的日期段（省请求、降低再次触发限流的概率）；</li>
     *   <li>续跑会**新建**一个采集任务（沿用原窗口语义），并在新任务的
     *       {@code request_params} 里写入 {@code resumedFrom}，形成可追溯的续跑链；</li>
     *   <li>幂等由底层唯一键兜底：即便窗口有重叠，重复行也只会被 skip，不会写脏。</li>
     * </ul>
     *
     * @param taskId 待续跑的采集任务主键（须为 FAILED / PARTIAL_SUCCESS / RETRYING）
     */
    public KlineCollectResult resumeTask(long taskId) {
        DataCollectionTask task = collectionTaskMapper.selectById(taskId);
        if (task == null) {
            throw new ServiceException("采集任务不存在：" + taskId);
        }
        if (!"KLINE".equals(task.getTaskType())) {
            throw new ServiceException("仅支持 KLINE 类型任务续跑，当前类型：" + task.getTaskType());
        }
        if (!RESUMABLE_STATUS.contains(task.getStatus())) {
            throw new ServiceException("任务状态为 " + task.getStatus()
                + "，不可续跑（仅 FAILED/PARTIAL_SUCCESS/RETRYING）");
        }
        Map<String, Object> params;
        try {
            params = json.readValue(task.getRequestParams(), Map.class);
        } catch (RuntimeException ex) {
            throw new ServiceException("任务 request_params 解析失败，无法确定原始窗口：" + ex.getMessage());
        }
        if (params == null || params.isEmpty()) {
            throw new ServiceException("任务 request_params 为空，无法续跑");
        }
        String source = str(params.get("source"));
        String instrumentCode = str(params.get("instrumentCode"));
        String exchangeCode = str(params.get("exchangeCode"));
        String timeframe = str(params.get("timeframe"));
        String reqBeg = str(params.get("begDate"));
        String reqEnd = str(params.get("endDate"));
        int adjust = params.get("adjust") instanceof Number n ? n.intValue() : 0;

        KlineResumePlanner.Plan plan = KlineResumePlanner.compute(
            task.getSuccessScope(), reqBeg, reqEnd, LocalDate.now(ZoneId.of(MARKET_ZONE)));
        if (!plan.needResume()) {
            throw new ServiceException("无需续跑：" + plan.reason());
        }
        log.info("断点续跑 task={} source={} instrument={} 窗口 {}~{} 依据：{}",
            task.getTaskCode(), source, instrumentCode, plan.begDate(), plan.endDate(), plan.reason());

        String symbol = KlineResumePlanner.deriveSymbol(instrumentCode, exchangeCode);
        int count = windowDays(plan);
        KlineCollectResult result;
        if (SOURCE_SINA.equals(source)) {
            result = collectSina(instrumentCode, exchangeCode, symbol, timeframe,
                plan.begDate(), plan.endDate(), Math.min(count + 10, 1023));
        } else if (SOURCE_TENCENT.equals(source)) {
            result = collectTencent(instrumentCode, exchangeCode, symbol, timeframe,
                adjust == 1 ? "qfq" : adjust == 2 ? "hfq" : "none",
                plan.begDate(), plan.endDate(), count + 10);
        } else if (SOURCE_EASTMONEY.equals(source)) {
            String secid = KlineResumePlanner.deriveSecid(instrumentCode, exchangeCode);
            if (secid == null) {
                throw new ServiceException("东财任务续跑需要 secid，但无法从 " + instrumentCode + "/"
                    + exchangeCode + " 推导（期货等），请按原参数手动重采");
            }
            result = collectEastmoney(instrumentCode, exchangeCode, secid, timeframe, adjust,
                plan.begDate(), plan.endDate());
        } else {
            throw new ServiceException("不支持的来源续跑：" + source);
        }
        markResumedFrom(result.taskId(), task.getPkId(), task.getTaskCode(), plan);
        return result;
    }

    /** 续跑窗口天数（用于新浪/腾讯的条数上限参数），限定 1~1023。 */
    private static int windowDays(KlineResumePlanner.Plan plan) {
        LocalDate b = KlineResumePlanner.parse(plan.begDate());
        LocalDate e = KlineResumePlanner.parse(plan.endDate());
        if (b == null || e == null) {
            return 1023;
        }
        long d = java.time.temporal.ChronoUnit.DAYS.between(b, e) + 1;
        return (int) Math.min(Math.max(d, 1), 1023);
    }

    /** 在新任务的 request_params 里写入续跑来源，形成可追溯的续跑链（失败不影响采集）。 */
    private void markResumedFrom(long newTaskId, long fromTaskId, String fromTaskCode,
                                 KlineResumePlanner.Plan plan) {
        try {
            DataCollectionTask t = collectionTaskMapper.selectById(newTaskId);
            if (t == null) {
                return;
            }
            Map<String, Object> p;
            try {
                p = json.readValue(t.getRequestParams(), Map.class);
            } catch (RuntimeException ex) {
                p = new LinkedHashMap<>();
            }
            if (p == null) {
                p = new LinkedHashMap<>();
            }
            p.put("resumedFrom", fromTaskId);
            p.put("resumedFromCode", fromTaskCode);
            p.put("resumeWindow", plan.begDate() + ".." + plan.endDate());
            p.put("resumeReason", plan.reason());
            DataCollectionTask upd = new DataCollectionTask();
            upd.setPkId(newTaskId);
            upd.setRequestParams(json.writeValueAsString(p));
            upd.setUpdateTime(LocalDateTime.now(ZoneOffset.UTC));
            collectionTaskMapper.updateById(upd);
        } catch (RuntimeException ex) {
            log.warn("记录续跑来源失败（不影响采集结果）task={} 原因={}", newTaskId, ex.getMessage());
        }
    }

    private static String str(Object v) {
        return v == null ? null : Objects.toString(v, null);
    }

    // ------------------------------------------------------------------

    private record Context(DataSource source, InstrumentEntity instrument, String timeframe, int adjust,
                           String begDate, String endDate, SourcePolicy policy,
                           DataCollectionTask task) {
    }

    private record Row(EastmoneyKlineAdapter.CanonicalBar bar, BigDecimal openInterest, BigDecimal settlement) {
    }

    private record Fetched(String url, String raw, List<Row> rows, int futureRejected, String vendorSymbol) {
    }

    @FunctionalInterface
    private interface Fetcher {
        Fetched fetch();
    }

    private Context prepare(String sourceCode, String instrumentCode, String exchangeCode, String timeframe,
                            int adjust, String begDate, String endDate, SourcePolicy policy) {
        if (adjust < 0 || adjust > 2) {
            throw new ServiceException("复权参数非法（0/1/2）：" + adjust);
        }
        LocalDate beg = parseDate(begDate, "起始日期", YMD);
        LocalDate end = parseDate(endDate, "结束日期", YMD);
        if (beg.isAfter(end)) {
            throw new ServiceException("日期窗口非法：beg > end");
        }
        if (end.isAfter(LocalDate.now(ZoneId.of(MARKET_ZONE)))) {
            throw new ServiceException("结束日期晚于当前市场日期，禁止采集未来窗口：" + endDate);
        }
        DataSource source = requireSource(sourceCode);
        InstrumentEntity instrument = requireInstrument(instrumentCode, exchangeCode);
        DataCollectionTask task = insertTask(sourceCode, instrumentCode, exchangeCode, timeframe, adjust, begDate, endDate);
        updateTaskStatus(task.getPkId(), CollectionTaskStatus.RUNNING.name(), null, null, null);
        return new Context(source, instrument, timeframe, adjust, begDate, endDate, policy, task);
    }

    private KlineCollectResult run(Context ctx, Fetcher fetcher) {
        long taskId = ctx.task.getPkId();
        long inserted = 0L, skipped = 0L, invalid = 0L, repaired = 0L;
        Long snapshotId = null;
        boolean snapshotSkipped = false;
        String minBar = null, maxBar = null;
        try {
            Fetched fetched = fetcher.fetch();
            String hash = DigestUtil.sha256Hex(fetched.raw());
            long snap = insertSnapshot(ctx, fetched, hash);
            snapshotSkipped = snap < 0L;
            snapshotId = snapshotSkipped ? null : Long.valueOf(snap);

            LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
            boolean isStock = "STOCK".equals(ctx.instrument.getProductType());
            LocalDate beg = LocalDate.parse(ctx.begDate, YMD);
            LocalDate end = LocalDate.parse(ctx.endDate, YMD);
            int outOfRange = 0;
            for (Row row : fetched.rows()) {
                // 新浪期货接口忽略日期参数、恒返回全量历史（实测 RB0 4301 根自 2009 起），
                // 故必须在落库前按请求窗口过滤，否则一次请求会把全历史灌进来。
                if (row.bar().tradeDate().isBefore(beg) || row.bar().tradeDate().isAfter(end)) {
                    outOfRange++;
                    continue;
                }
                if (!isValidOhlc(row.bar())) {
                    invalid++;
                    continue;
                }
                LocalDateTime barTime = row.bar().tradeDate().atStartOfDay();
                // 复权口径分流（V1_56_0）：qfq/hfq 走 quantpf_market_bar_adjusted，
                // 因为主表唯一键不含 adjust_flag，写进去必然与不复权行撞键（实测 skipped=9）。
                // 不复权（none）仍走主表，保证既有 7.7 万行语义不变。
                if (!"none".equals(adjustFlagOf(ctx.adjust))) {
                    switch (upsertAdjusted(ctx, row, barTime, nowUtc, fetched.vendorSymbol())) {
                        case INSERTED -> inserted++;
                        case REPAIRED -> repaired++;
                        case SKIPPED -> skipped++;
                    }
                    continue;
                }
                MarketBar existing = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
                    .eq(MarketBar::getInstrumentId, ctx.instrument.getId())
                    .eq(MarketBar::getTimeframe, ctx.timeframe)
                    .eq(MarketBar::getBarTime, barTime));
                if (existing != null) {
                    // REPAIR 语义：只补空缺字段（持仓量/结算价/成交额/换手率），不改写既有非空值，
                    // 也不改 OHLC/成交量——避免覆盖已审核数据。
                    MarketBar patch = new MarketBar();
                    patch.setId(existing.getId());
                    boolean need = false;
                    if (existing.getOpenInterest() == null && row.openInterest() != null) {
                        patch.setOpenInterest(row.openInterest());
                        need = true;
                    }
                    if (existing.getSettlementPrice() == null && row.settlement() != null) {
                        patch.setSettlementPrice(row.settlement());
                        need = true;
                    }
                    if (need) {
                        marketBarMapper.updateById(patch);
                        repaired++;
                    } else {
                        skipped++;
                    }
                    continue;
                }
                MarketBar entity = new MarketBar();
                entity.setId(snowflake.nextId());
                entity.setInstrumentId(ctx.instrument.getId());
                entity.setTimeframe(ctx.timeframe);
                entity.setBarTime(barTime);
                entity.setOpenPrice(row.bar().open());
                entity.setHighPrice(row.bar().high());
                entity.setLowPrice(row.bar().low());
                entity.setClosePrice(row.bar().close());
                entity.setVolume(normalizeVolume(row.bar().volume(), ctx.instrument.getProductType(),
                    fetched.vendorSymbol(), ctx.policy));
                entity.setTurnover(normalizeTurnover(row.bar().amount(), ctx.policy));
                entity.setSource(ctx.source.getSourceCode());
                entity.setCreatedAt(nowUtc);
                entity.setAvailableAt(nowUtc);
                entity.setTurnoverRate(row.bar().turnoverRate());
                entity.setAdjustFlag(adjustFlagOf(ctx.adjust));
                entity.setOpenInterest(row.openInterest());
                entity.setSettlementPrice(row.settlement());
                try {
                    marketBarMapper.insert(entity);
                    inserted++;
                } catch (org.springframework.dao.DuplicateKeyException ex) {
                    skipped++;
                }
                String d = row.bar().tradeDate().toString();
                if (minBar == null || d.compareTo(minBar) < 0) {
                    minBar = d;
                }
                if (maxBar == null || d.compareTo(maxBar) > 0) {
                    maxBar = d;
                }
            }
            String status = (invalid > 0 || fetched.futureRejected() > 0)
                ? CollectionTaskStatus.PARTIAL_SUCCESS.name() : CollectionTaskStatus.SUCCEEDED.name();
            String successScope = "inserted=" + inserted + ";repaired=" + repaired + ";skipped=" + skipped
                + ";invalid=" + invalid + ";future=" + fetched.futureRejected()
                + ";outOfRange=" + outOfRange
                + ";unit=" + unitPolicyOf(ctx.instrument.getProductType(), ctx.policy)
                + ";coverage=" + (minBar == null ? "EMPTY" : minBar + ".." + maxBar)
                + ";vendorSymbol=" + fetched.vendorSymbol();
            finishTask(taskId, status, successScope, invalid > 0 ? "OHLC_INVALID_ROWS=" + invalid : null);
            log.info("K线采集完成 task={} source={} instrument={} timeframe={} inserted={} skipped={} invalid={} future={}",
                ctx.task.getTaskCode(), ctx.source.getSourceCode(), ctx.instrument.getInstrumentCode(),
                ctx.timeframe, inserted, skipped, invalid, fetched.futureRejected());
            return new KlineCollectResult(taskId, ctx.task.getTaskCode(), status,
                ctx.instrument.getInstrumentCode(), ctx.instrument.getExchangeCode(), fetched.vendorSymbol(),
                ctx.timeframe, ctx.adjust, ctx.begDate, ctx.endDate,
                fetched.rows().size() + fetched.futureRejected(), inserted, repaired, skipped, invalid,
                fetched.futureRejected(), minBar, maxBar,
                unitPolicyOf(ctx.instrument.getProductType(), ctx.policy),
                snapshotId, snapshotSkipped,
                "过渡期 TEST/UNVERIFIED 数据：仅供内部联调，未经授权审核不得对 TA 外发");
        } catch (RuntimeException ex) {
            // ★ P3 断点续跑的关键修复（2026-12-13）：
            // 此前失败时 successScope 传 null，导致「已成功落库到哪一天」这个锚点丢失，
            // 续跑只能从头再来（既浪费请求又更容易再次触发限流）。
            // 现在即使失败也如实记录 coverage，让下次能从 maxBar+1 接着跑。
            String partialScope = "inserted=" + inserted + ";skipped=" + skipped + ";invalid=" + invalid
                + ";coverage=" + (maxBar == null ? "EMPTY" : minBar + ".." + maxBar);
            updateTaskStatus(taskId, CollectionTaskStatus.FAILED.name(), partialScope,
                "inserted=" + inserted + ";skipped=" + skipped + ";invalid=" + invalid,
                ex.getClass().getSimpleName());
            log.error("K线采集失败 task={} source={} instrument={} timeframe={} err={}",
                ctx.task.getTaskCode(), ctx.source.getSourceCode(), ctx.instrument.getInstrumentCode(),
                ctx.timeframe, ex.getMessage());
            throw ex instanceof ServiceException se ? se : new ServiceException("K线采集失败：" + ex.getMessage(), ex);
        }
    }

    private DataSource requireSource(String sourceCode) {
        DataSource source = dataSourceMapper.selectOne(new LambdaQueryWrapper<DataSource>()
            .eq(DataSource::getSourceCode, sourceCode));
        if (source == null || !ALLOWED_SOURCE_STATUS.contains(source.getStatus())
            || (source.getExpiryDate() != null && source.getExpiryDate().isBefore(LocalDate.now()))) {
            throw new ServiceException("来源尚未启用或已到期，请先在数据源管理登记 " + sourceCode + " 并审核可用性");
        }
        return source;
    }

    private InstrumentEntity requireInstrument(String instrumentCode, String exchangeCode) {
        if (instrumentCode == null || instrumentCode.isBlank()) {
            throw new ServiceException("instrumentCode 不能为空");
        }
        List<InstrumentEntity> hits = instrumentMapper.selectList(new LambdaQueryWrapper<InstrumentEntity>()
            .eq(InstrumentEntity::getInstrumentCode, instrumentCode)
            .eq(exchangeCode != null && !exchangeCode.isBlank(), InstrumentEntity::getExchangeCode, exchangeCode));
        if (hits.isEmpty()) {
            throw new ServiceException("标的未登记（本服务不自动创建标的）：" + instrumentCode);
        }
        if (hits.size() > 1) {
            throw new ServiceException("标的编码命中多条（请传 exchangeCode 精确指定）：" + instrumentCode);
        }
        InstrumentEntity instrument = hits.get(0);
        if (!"ACTIVE".equals(instrument.getStatus())) {
            throw new ServiceException("标的状态不可采集：" + instrumentCode + " status=" + instrument.getStatus());
        }
        return instrument;
    }

    private DataCollectionTask insertTask(String sourceCode, String instrumentCode, String exchangeCode,
                                          String timeframe, int adjust, String begDate, String endDate) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("source", sourceCode);
        params.put("instrumentCode", instrumentCode);
        params.put("exchangeCode", exchangeCode);
        params.put("timeframe", timeframe);
        params.put("adjust", adjust);
        params.put("begDate", begDate);
        params.put("endDate", endDate);
        DataCollectionTask task = new DataCollectionTask();
        task.setPkId(snowflake.nextId());
        task.setTaskCode("CLT" + task.getPkId());
        task.setTaskType("KLINE");
        task.setRequestParams(json.writeValueAsString(params));
        task.setStatus(CollectionTaskStatus.CREATED.name());
        task.setRetryCount(0);
        task.setSchedulerType("MANUAL");
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        task.setCreateTime(now);
        task.setUpdateTime(now);
        collectionTaskMapper.insert(task);
        return task;
    }

    private void updateTaskStatus(Long taskId, String status, String successScope, String failureScope, String errorCode) {
        DataCollectionTask update = new DataCollectionTask();
        update.setPkId(taskId);
        update.setStatus(status);
        update.setSuccessScope(successScope);
        update.setFailureScope(failureScope);
        update.setErrorCode(errorCode);
        update.setUpdateTime(LocalDateTime.now(ZoneOffset.UTC));
        if (CollectionTaskStatus.RUNNING.name().equals(status)) {
            update.setStartedAt(update.getUpdateTime());
        }
        if (status.equals(CollectionTaskStatus.SUCCEEDED.name())
            || status.equals(CollectionTaskStatus.PARTIAL_SUCCESS.name())
            || status.equals(CollectionTaskStatus.FAILED.name())) {
            update.setFinishedAt(update.getUpdateTime());
        }
        collectionTaskMapper.updateById(update);
    }

    private void finishTask(Long taskId, String status, String successScope, String errorCode) {
        updateTaskStatus(taskId, status, successScope, null, errorCode);
    }

    private long insertSnapshot(Context ctx, Fetched fetched, String contentHash) {
        String idempotencyKey = ctx.source.getSourceCode() + ":kline:" + contentHash;
        Long exist = snapshotMapper.selectCount(new LambdaQueryWrapper<DataRawSnapshot>()
            .eq(DataRawSnapshot::getIdempotencyKey, idempotencyKey));
        if (exist != null && exist > 0) {
            return -1L;
        }
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        DataRawSnapshot snapshot = new DataRawSnapshot();
        snapshot.setPkId(snowflake.nextId());
        snapshot.setSnapshotId("RS-" + snapshot.getPkId());
        snapshot.setSourceId(ctx.source.getPkId());
        snapshot.setExternalId(ctx.instrument.getInstrumentCode() + "|" + fetched.vendorSymbol()
            + "|" + ctx.timeframe + "|" + ctx.adjust + "|" + ctx.begDate + "|" + ctx.endDate);
        snapshot.setRequestTime(now);
        snapshot.setObservedAt(now);
        snapshot.setPublishedAt(now);
        snapshot.setAvailableAt(now);
        snapshot.setContentHash(contentHash);
        snapshot.setRawContent(fetched.raw());
        snapshot.setResponseStatus("SUCCESS");
        snapshot.setParserVersion(ctx.source.getSourceCode().toLowerCase() + "-kline-v1");
        snapshot.setResponseSchemaVersion("daily-2026-12");
        snapshot.setAuthorizationStatus("PENDING");
        snapshot.setIdempotencyKey(idempotencyKey);
        snapshot.setCreateTime(now);
        snapshotMapper.insert(snapshot);
        return snapshot.getPkId();
    }

    private static boolean isValidOhlc(EastmoneyKlineAdapter.CanonicalBar bar) {
        if (bar.open() == null || bar.high() == null || bar.low() == null || bar.close() == null) {
            return false;
        }
        if (bar.high().compareTo(bar.low()) < 0) {
            return false;
        }
        if (bar.high().compareTo(bar.open()) < 0 || bar.high().compareTo(bar.close()) < 0) {
            return false;
        }
        if (bar.low().compareTo(bar.open()) > 0 || bar.low().compareTo(bar.close()) > 0) {
            return false;
        }
        if (bar.volume() != null && bar.volume().signum() < 0) {
            return false;
        }
        return bar.amount() == null || bar.amount().signum() >= 0;
    }

    /** 复权行写入结果（替代直接改外层计数器，避免方法间共享可变局部变量）。 */
    private enum AdjustedWrite {
        /** 新增一行。 */
        INSERTED,
        /** 命中已存在，且无可补字段。 */
        SKIPPED,
        /** 命中已存在，但补了空字段（计入 repaired）。 */
        REPAIRED
    }

    /**
     * 复权行幂等写入（V1_56_0 {@code quantpf_market_bar_adjusted}）。
     *
     * <p>唯一键 {@code (instrument_id,timeframe,bar_time,adjust_flag,source)}，
     * 因此 qfq/hfq 与多来源可并存。命中时**只补空字段**（复权因子/成交额/换手率），
     * 不改写既有价格与成交量，与主表 REPAIR 语义一致。</p>
     *
     * <p>复权因子 = 复权收盘价 / 不复权收盘价。基准不复权行按
     * {@code (instrument_id, timeframe, bar_time)} 在**主表**中查；查不到则
     * {@code baseBarPkId} 与 {@code adjustFactor} 均留 NULL——不臆造。</p>
     */
    private AdjustedWrite upsertAdjusted(Context ctx, Row row, LocalDateTime barTime, LocalDateTime nowUtc,
                                         String vendorSymbol) {
        String adjustFlag = adjustFlagOf(ctx.adjust);
        MarketBarAdjusted existing = marketBarAdjustedMapper.selectOne(
            new LambdaQueryWrapper<MarketBarAdjusted>()
                .eq(MarketBarAdjusted::getInstrumentId, ctx.instrument.getId())
                .eq(MarketBarAdjusted::getTimeframe, ctx.timeframe)
                .eq(MarketBarAdjusted::getBarTime, barTime)
                .eq(MarketBarAdjusted::getAdjustFlag, adjustFlag)
                .eq(MarketBarAdjusted::getSource, ctx.source.getSourceCode()));
        if (existing != null) {
            MarketBarAdjusted patch = new MarketBarAdjusted();
            patch.setPkId(existing.getPkId());
            boolean need = false;
            if (existing.getTurnover() == null && row.bar().amount() != null) {
                patch.setTurnover(normalizeTurnover(row.bar().amount(), ctx.policy));
                need = true;
            }
            if (existing.getTurnoverRate() == null && row.bar().turnoverRate() != null) {
                patch.setTurnoverRate(row.bar().turnoverRate());
                need = true;
            }
            if (existing.getAdjustFactor() == null) {
                BigDecimal factor = resolveAdjustFactor(ctx, row, barTime);
                if (factor != null) {
                    patch.setAdjustFactor(factor);
                    need = true;
                }
            }
            if (need) {
                marketBarAdjustedMapper.updateById(patch);
                return AdjustedWrite.REPAIRED;
            }
            return AdjustedWrite.SKIPPED;
        }
        // 基准不复权行（用于复权因子与反查；查不到不报错，只是留 NULL）
        MarketBar base = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
            .eq(MarketBar::getInstrumentId, ctx.instrument.getId())
            .eq(MarketBar::getTimeframe, ctx.timeframe)
            .eq(MarketBar::getBarTime, barTime));
        BigDecimal factor = null;
        if (base != null && base.getClosePrice() != null && row.bar().close() != null
            && base.getClosePrice().compareTo(BigDecimal.ZERO) != 0) {
            factor = row.bar().close().divide(base.getClosePrice(), 8, java.math.RoundingMode.HALF_UP);
        }
        MarketBarAdjusted entity = new MarketBarAdjusted()
            .setPkId(snowflake.nextId())
            .setInstrumentId(ctx.instrument.getId())
            .setTimeframe(ctx.timeframe)
            .setBarTime(barTime)
            .setAdjustFlag(adjustFlag)
            .setSource(ctx.source.getSourceCode())
            .setOpenPrice(row.bar().open())
            .setHighPrice(row.bar().high())
            .setLowPrice(row.bar().low())
            .setClosePrice(row.bar().close())
            .setVolume(normalizeVolume(row.bar().volume(), ctx.instrument.getProductType(),
                vendorSymbol, ctx.policy))
            .setTurnover(normalizeTurnover(row.bar().amount(), ctx.policy))
            .setTurnoverRate(row.bar().turnoverRate())
            .setBaseBarPkId(base == null ? null : base.getId())
            .setAdjustFactor(factor)
            .setPitVersion(adjustFlag + "-daily-v1")
            .setAvailableAt(nowUtc)
            .setQualityStatus("READY")
            .setRemark("过渡期 " + ctx.source.getSourceCode() + " 复权源；基准不复权行"
                + (base == null ? "未找到" : "已关联"));
        try {
            marketBarAdjustedMapper.insert(entity);
            return AdjustedWrite.INSERTED;
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            return AdjustedWrite.SKIPPED;
        }
    }

    private BigDecimal resolveAdjustFactor(Context ctx, Row row, LocalDateTime barTime) {
        MarketBar base = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
            .eq(MarketBar::getInstrumentId, ctx.instrument.getId())
            .eq(MarketBar::getTimeframe, ctx.timeframe)
            .eq(MarketBar::getBarTime, barTime));
        if (base == null || base.getClosePrice() == null || row.bar().close() == null
            || base.getClosePrice().compareTo(BigDecimal.ZERO) == 0) {
            return null;
        }
        return row.bar().close().divide(base.getClosePrice(), 8, java.math.RoundingMode.HALF_UP);
    }

    /**
     * 成交量单位口径（关键差异，已实测）：
     * <ul>
     *   <li>东财 A 股返回「手」，库内 Tushare 口径为「股」→ ×100；</li>
     *   <li>东财期货/指数 → 源值原样；</li>
     *   <li>新浪返回「股」（A 股）与「手」（期货）→ 均不换算；</li>
     *   <li>腾讯返回「手」（A 股）→ ×100，与东财同口径。</li>
     * </ul>
     */
    static BigDecimal normalizeVolume(BigDecimal volume, String productType, String vendorSymbol, SourcePolicy policy) {
        if (volume == null) {
            return null;
        }
        boolean needTimes100 = ("STOCK".equals(productType) || "FUND".equals(productType))
            && policy.stockVolumeTimes100();
        return needTimes100 ? volume.multiply(BigDecimal.valueOf(100L)) : volume;
    }

    /**
     * 成交额单位口径（用户 2026-12-13 决策：<b>全系统统一「万元」</b>，存储与展示一致）。
     *
     * <p>实测各源口径：</p>
     * <ul>
     *   <li><b>东财</b> {@code klines} 的 amount 列为「元」（如浦发 2024-01-02 约 3.6e8）→
     *       <b>÷10000 转万元</b>；A 股/ETF 与期货同此口径（都是金额）。</li>
     *   <li><b>交易所官网</b>（上期所 dat / 郑商所 txt）原生即「万元」→ 原样不动
     *       （该链路走 {@link ExchangeDailyAdapter} → {@link WeightedIndexService}，不经本方法）。</li>
     *   <li><b>新浪 / 腾讯</b> K 线不提供成交额（恒为 NULL）→ 无换算问题。</li>
     * </ul>
     *
     * <p>因此本方法只对东财来源做换算；其余来源原样返回，避免重复换算（÷10000 执行两次等于错 1e8 倍）。</p>
     */
    static BigDecimal normalizeTurnover(BigDecimal amount, SourcePolicy policy) {
        if (amount == null || policy == null) {
            return amount;
        }
        if (!SOURCE_EASTMONEY.equals(policy.source())) {
            return amount;
        }
        return amount.divide(BigDecimal.valueOf(10000L), 8, java.math.RoundingMode.HALF_UP);
    }

    private static String unitPolicyOf(String productType, SourcePolicy policy) {
        boolean lotSource = SOURCE_EASTMONEY.equals(policy.source()) || SOURCE_TENCENT.equals(policy.source());
        boolean equity = "STOCK".equals(productType) || "FUND".equals(productType);
        // 成交额统一「万元」（用户 2026-12-13 决策）；东财源为元，故 ÷10000
        String turnoverUnit = SOURCE_EASTMONEY.equals(policy.source()) ? "成交额元→万元(÷10000)" : "成交额万元/无";
        if (lotSource) {
            // 东财/腾讯对 A 股与 ETF 返回「手」，落库统一换算成「股」；期货原样
            return (equity ? "A股手→股(×100)" : "源值原样(" + productType + ")") + "/" + turnoverUnit;
        }
        // 新浪：A 股已是「股」不换算；期货「手」不换算
        return (equity ? "A股股(不换算)" : "期货手(不换算)") + "/" + turnoverUnit;
    }

    private static String adjustFlagOf(int adjust) {
        return switch (adjust) {
            case 1 -> "qfq";
            case 2 -> "hfq";
            default -> "none";
        };
    }

    private static LocalDate parseDate(String value, String label, DateTimeFormatter fmt) {
        if (value == null || value.isBlank()) {
            throw new ServiceException(label + "不能为空（格式 yyyyMMdd）");
        }
        try {
            return LocalDate.parse(value.trim(), fmt);
        } catch (DateTimeParseException ex) {
            throw new ServiceException(label + "格式非法（应为 yyyyMMdd）：" + value);
        }
    }
}
