package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBar;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarMapper;
import com.quantpf.marketdata.collect.ExchangeDailyAdapter;
import com.quantpf.marketdata.collect.ExchangeProperties;
import com.quantpf.marketdata.collect.WeightedIndexCalculator;
import com.quantpf.marketdata.collect.WeightedIndexService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 加权行情（8888）浏览、重算与校验。
 *
 * <p><b>口径必须说清楚</b>：本页看到的 8888 序列是**本系统按持仓量加权合成**的
 * 派生数据（{@code source=DERIVED_WEIGHTED}、{@code pit_version=weighted-oi-v1}），
 * 不是任何平台的原生加权值。它与 9999 主连是两件不同的事：</p>
 * <ul>
 *   <li><b>主连 9999</b>：外部平台给的主力合约连续序列（含换月价差处理）；</li>
 *   <li><b>加权 8888</b>：同日全部在市合约按持仓量横截面加权，**不做跨日链接**。</li>
 * </ul>
 * <p>因此两者的价格水平不可直接比较，也不能互相替代。</p>
 *
 * <p>权限：查看 {@code quant:weighted:list}、重算 {@code quant:weighted:rebuild}、
 * 校验 {@code quant:weighted:verify}（菜单见 V1_57_0）。</p>
 */
@Tag(name = "加权行情", description = "8888 加权序列：按持仓量合成，记录算法版本与成分合约数")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/weighted")
public class QuantWeightedBarController extends BaseController {

    private final MarketBarMapper marketBarMapper;
    private final InstrumentMapper instrumentMapper;
    private final WeightedIndexService weightedIndexService;
    private final WeightedIndexCalculator calculator;
    private final ExchangeDailyAdapter exchangeAdapter;
    private final ExchangeProperties exchangeProps;

    /** 分页查加权序列。 */
    @SaCheckPermission("quant:weighted:list")
    @Operation(summary = "分页查询加权序列")
    @GetMapping("/list")
    public R<PageResult<Map<String, Object>>> list(
        @RequestParam(required = false) String instrumentCode,
        @RequestParam(required = false) String timeframe,
        @RequestParam(required = false) String begDate,
        @RequestParam(required = false) String endDate,
        PageQuery pageQuery) {

        LambdaQueryWrapper<MarketBar> w = new LambdaQueryWrapper<MarketBar>()
            .eq(MarketBar::getSource, WeightedIndexCalculator.SOURCE);
        if (instrumentCode != null && !instrumentCode.isBlank()) {
            Long iid = resolveInstrumentId(instrumentCode.trim());
            if (iid == null) {
                return R.ok(PageResult.build(List.of(), 0L));
            }
            w.eq(MarketBar::getInstrumentId, iid);
        }
        if (timeframe != null && !timeframe.isBlank()) {
            w.eq(MarketBar::getTimeframe, timeframe);
        }
        if (begDate != null && !begDate.isBlank()) {
            w.ge(MarketBar::getBarTime, parse(begDate));
        }
        if (endDate != null && !endDate.isBlank()) {
            w.le(MarketBar::getBarTime, parse(endDate));
        }
        w.orderByDesc(MarketBar::getBarTime).orderByAsc(MarketBar::getInstrumentId);
        Page<MarketBar> page = marketBarMapper.selectPage(pageQuery.build(), w);
        Map<Long, InstrumentEntity> cache = new LinkedHashMap<>();
        Page<Map<String, Object>> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pkId", b.getId());
            m.put("instrumentId", b.getInstrumentId());
            InstrumentEntity ins = cache.computeIfAbsent(b.getInstrumentId(),
                id -> instrumentMapper.selectById(id));
            m.put("instrumentCode", ins == null ? null : ins.getInstrumentCode());
            m.put("instrumentName", ins == null ? null : ins.getInstrumentName());
            m.put("timeframe", b.getTimeframe());
            m.put("tradeDate", b.getBarTime() == null ? null : b.getBarTime().toLocalDate().toString());
            m.put("open", b.getOpenPrice());
            m.put("high", b.getHighPrice());
            m.put("low", b.getLowPrice());
            m.put("close", b.getClosePrice());
            m.put("volume", b.getVolume());
            m.put("openInterest", b.getOpenInterest());
            m.put("turnover", b.getTurnover());
            // 单位随行下发，避免前端自行猜测（全系统统一「万元」）
            m.put("turnoverUnit", WeightedIndexCalculator.TURNOVER_UNIT);
            m.put("algorithmVersion", b.getPitVersion());
            m.put("source", b.getSource());
            return m;
        }).toList());
        return R.ok(PageResult.build(out.getRecords(), out.getTotal()));
    }

    /** 算法说明（前端展示用，避免使用者误以为是平台原生值）。 */
    @SaCheckPermission("quant:weighted:list")
    @Operation(summary = "加权算法说明")
    @GetMapping("/algorithm")
    public R<Map<String, Object>> algorithm() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", WeightedIndexCalculator.VERSION);
        m.put("source", WeightedIndexCalculator.SOURCE);
        m.put("weight", "持仓量(open_interest)");
        m.put("formula", "wPrice = Σ(price_i × oi_i) / Σ(oi_i)；量额持仓为线性加总");
        m.put("excludes", "持仓量<=0 或四价不齐的合约当日退出加权，并在 excludedCount 计数");
        m.put("notLinked", "不做跨日链接：本序列是逐日横截面加权，与 9999 主连的换月链接不是一回事");
        m.put("turnoverUnit", "成交额统一「万元」（系统全链路口径：存储与展示一致，不做元/万元换算）");
        m.put("productExchange", exchangeProps.getProductExchange());
        return R.ok(m);
    }

    /** 单品种单日重算。 */
    public record RebuildRequest(
        @NotBlank(message = "品种代码不能为空") String productCode,
        @NotBlank(message = "交易日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "日期格式应为 yyyyMMdd") String tradeDate) {
    }

    @SaCheckPermission("quant:weighted:rebuild")
    @RepeatSubmit()
    @Log(title = "加权重算", businessType = BusinessType.UPDATE)
    @Operation(summary = "单品种单日加权合成")
    @PostMapping("/rebuild")
    public R<WeightedIndexService.RebuildResult> rebuild(@Valid @RequestBody RebuildRequest req) {
        return R.ok(weightedIndexService.rebuild(req.productCode(), req.tradeDate()));
    }

    /** 区间批量重算。 */
    public record RebuildRangeRequest(
        @NotBlank(message = "品种代码不能为空") String productCode,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate) {
    }

    @SaCheckPermission("quant:weighted:rebuild")
    @Log(title = "加权区间重算", businessType = BusinessType.UPDATE)
    @Operation(summary = "按区间逐交易日合成加权序列（非交易日自动跳过并计数）")
    @PostMapping("/rebuild-range")
    public R<WeightedIndexService.BatchResult> rebuildRange(@Valid @RequestBody RebuildRangeRequest req) {
        return R.ok(weightedIndexService.rebuildRange(req.productCode(), req.begDate(), req.endDate()));
    }

    /**
     * 用「新浪单合约」路径合成区间加权（交易所快照不可用时的兜底）。
     *
     * <p>适用大商所（官网反爬）与东财只保留近期数据的情况，如豆粕 M。
     * 已通过双源交叉验证：与东财算出的加权收盘完全一致（相对误差 0）。</p>
     */
    @SaCheckPermission("quant:weighted:rebuild")
    @Log(title = "加权合成(合约路径)", businessType = BusinessType.UPDATE)
    @Operation(summary = "新浪单合约路径合成加权（兜底：交易所不可用时）")
    @PostMapping("/rebuild-range-contracts")
    public R<WeightedIndexService.BatchResult> rebuildRangeContracts(
        @Valid @RequestBody RebuildRangeRequest req) {
        return R.ok(weightedIndexService.rebuildRangeFromSinaContracts(
            req.productCode(), req.begDate(), req.endDate()));
    }

    /**
     * 加权校验：用「交易所全合约」与「库内已存加权值」逐日比对，
     * 复算库内值是否仍等于当前算法输出（用于发现算法漂移或数据被误改）。
     */
    public record VerifyRequest(
        @NotBlank(message = "品种代码不能为空") String productCode,
        @NotBlank(message = "交易日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "日期格式应为 yyyyMMdd") String tradeDate,
        String tolerance) {
    }

    @SaCheckPermission("quant:weighted:verify")
    @Operation(summary = "加权校验：复算当日并与库内值比对")
    @PostMapping("/verify")
    public R<Map<String, Object>> verify(@Valid @RequestBody VerifyRequest req) {
        String product = req.productCode().trim().toUpperCase();
        String venueCode = exchangeProps.getProductExchange().get(product);
        if (venueCode == null) {
            return R.fail("品种未配置交易所映射：" + product);
        }
        ExchangeDailyAdapter.Venue venue = ExchangeDailyAdapter.Venue.valueOf(venueCode);
        var fetched = exchangeAdapter.fetch(venue, java.time.LocalDate.parse(req.tradeDate(),
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")));
        var grouped = ExchangeDailyAdapter.groupByProduct(fetched.quotes());
        WeightedIndexCalculator.WeightedQuote recomputed =
            calculator.compute(product, grouped.getOrDefault(product, List.of()));
        if (recomputed == null) {
            return R.fail("无可加权合约");
        }
        Long iid = resolveInstrumentId(product + "8888");
        WeightedIndexCalculator.WeightedQuote stored = null;
        if (iid != null) {
            MarketBar bar = marketBarMapper.selectOne(new LambdaQueryWrapper<MarketBar>()
                .eq(MarketBar::getInstrumentId, iid)
                .eq(MarketBar::getTimeframe, "DAY")
                .eq(MarketBar::getBarTime, java.time.LocalDate.parse(req.tradeDate(),
                    java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay()));
            if (bar != null) {
                stored = new WeightedIndexCalculator.WeightedQuote(product, bar.getOpenPrice(),
                    bar.getHighPrice(), bar.getLowPrice(), bar.getClosePrice(), bar.getVolume(),
                    bar.getOpenInterest(), bar.getTurnover(), -1, -1, null, null);
            }
        }
        BigDecimal tol = req.tolerance() == null || req.tolerance().isBlank()
            ? null : new BigDecimal(req.tolerance());
        WeightedIndexCalculator.VerifyResult vr = calculator.verify(stored, recomputed, tol);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("productCode", product);
        m.put("tradeDate", req.tradeDate());
        m.put("algorithmVersion", WeightedIndexCalculator.VERSION);
        m.put("usedContracts", recomputed.usedCount());
        m.put("excludedContracts", recomputed.excludedCount());
        m.put("minContract", recomputed.minContract());
        m.put("maxContract", recomputed.maxContract());
        m.put("storedClose", stored == null ? null : stored.close());
        m.put("recomputedClose", recomputed.close());
        m.put("consistent", vr.consistent());
        m.put("detail", vr.detail());
        m.put("maxRelativeError", vr.maxRelativeError());
        m.put("note", stored == null
            ? "库内无该日加权行，仅返回复算值（先执行 rebuild 落库再校验）"
            : "库内值已与当前算法复算值比对");
        return R.ok(m);
    }

    private Long resolveInstrumentId(String code) {
        List<InstrumentEntity> hits = instrumentMapper.selectList(
            new LambdaQueryWrapper<InstrumentEntity>().eq(InstrumentEntity::getInstrumentCode, code));
        return hits.isEmpty() ? null : hits.get(0).getId();
    }

    private static java.time.LocalDateTime parse(String ymd) {
        return java.time.LocalDate.parse(ymd,
            java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay();
    }
}
