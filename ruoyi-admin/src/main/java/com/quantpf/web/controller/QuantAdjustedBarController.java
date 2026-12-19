package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.quantpf.domain.entity.InstrumentEntity;
import com.quantpf.domain.entity.MarketBarAdjusted;
import com.quantpf.domain.persistence.mapper.InstrumentMapper;
import com.quantpf.domain.persistence.mapper.MarketBarAdjustedMapper;
import com.quantpf.marketdata.collect.KlineCollectResult;
import com.quantpf.marketdata.collect.KlineCollectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 复权行情（qfq/hfq）浏览与维护（V1_56_0 新表 {@code quantpf_market_bar_adjusted}）。
 *
 * <p>为什么要独立接口而不是塞进既有 K 线查询：复权行情与不复权行情**分表存储**，
 * 语义不同（前复权/后复权/不复权是三种互不等价的口径），混在同一个列表里
 * 会让使用者误把复权价当真实成交价。故本控制器只服务复权表，且响应中强制带
 * {@code adjustFlag} 与 {@code adjustFactor}。</p>
 *
 * <p>权限：查看 {@code quant:adjusted:list}、采集 {@code quant:adjusted:collect}、
 * 删除 {@code quant:adjusted:remove}（菜单见 V1_57_0）。</p>
 */
@Tag(name = "复权行情", description = "前复权/后复权行情浏览与维护（独立于不复权主表）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/adjusted")
public class QuantAdjustedBarController extends BaseController {

    private final MarketBarAdjustedMapper adjustedMapper;
    private final InstrumentMapper instrumentMapper;
    private final KlineCollectionService klineCollectionService;

    /** 分页查询复权行情。 */
    @SaCheckPermission("quant:adjusted:list")
    @Operation(summary = "分页查询复权行情")
    @GetMapping("/list")
    public R<PageResult<Map<String, Object>>> list(
        @RequestParam(required = false) String instrumentCode,
        @RequestParam(required = false) String timeframe,
        @RequestParam(required = false) String adjustFlag,
        @RequestParam(required = false) String source,
        @RequestParam(required = false) String begDate,
        @RequestParam(required = false) String endDate,
        PageQuery pageQuery) {

        LambdaQueryWrapper<MarketBarAdjusted> w = new LambdaQueryWrapper<>();
        if (instrumentCode != null && !instrumentCode.isBlank()) {
            Long iid = resolveInstrumentId(instrumentCode.trim());
            if (iid == null) {
                return R.ok(PageResult.build(List.of(), 0L));
            }
            w.eq(MarketBarAdjusted::getInstrumentId, iid);
        }
        if (timeframe != null && !timeframe.isBlank()) {
            w.eq(MarketBarAdjusted::getTimeframe, timeframe);
        }
        if (adjustFlag != null && !adjustFlag.isBlank()) {
            w.eq(MarketBarAdjusted::getAdjustFlag, adjustFlag);
        }
        if (source != null && !source.isBlank()) {
            w.eq(MarketBarAdjusted::getSource, source);
        }
        if (begDate != null && !begDate.isBlank()) {
            w.ge(MarketBarAdjusted::getBarTime, java.time.LocalDate.parse(begDate,
                java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay());
        }
        if (endDate != null && !endDate.isBlank()) {
            w.le(MarketBarAdjusted::getBarTime, java.time.LocalDate.parse(endDate,
                java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd")).atStartOfDay());
        }
        w.orderByDesc(MarketBarAdjusted::getBarTime).orderByAsc(MarketBarAdjusted::getInstrumentId);
        Page<MarketBarAdjusted> page = adjustedMapper.selectPage(pageQuery.build(), w);
        Map<Long, InstrumentEntity> cache = new LinkedHashMap<>();
        Page<Map<String, Object>> out = new Page<>(page.getCurrent(), page.getSize(), page.getTotal());
        out.setRecords(page.getRecords().stream().map(b -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("pkId", b.getPkId());
            m.put("instrumentId", b.getInstrumentId());
            InstrumentEntity ins = cache.computeIfAbsent(b.getInstrumentId(),
                id -> instrumentMapper.selectById(id));
            m.put("instrumentCode", ins == null ? null : ins.getInstrumentCode());
            m.put("instrumentName", ins == null ? null : ins.getInstrumentName());
            m.put("timeframe", b.getTimeframe());
            m.put("tradeDate", b.getBarTime() == null ? null : b.getBarTime().toLocalDate().toString());
            m.put("adjustFlag", b.getAdjustFlag());
            m.put("source", b.getSource());
            m.put("open", b.getOpenPrice());
            m.put("high", b.getHighPrice());
            m.put("low", b.getLowPrice());
            m.put("close", b.getClosePrice());
            m.put("volume", b.getVolume());
            m.put("turnover", b.getTurnover());
            m.put("turnoverUnit", "万元");
            m.put("turnoverRate", b.getTurnoverRate());
            m.put("baseBarPkId", b.getBaseBarPkId());
            m.put("adjustFactor", b.getAdjustFactor());
            m.put("pitVersion", b.getPitVersion());
            m.put("qualityStatus", b.getQualityStatus());
            m.put("remark", b.getRemark());
            return m;
        }).toList());
        return R.ok(PageResult.build(out.getRecords(), out.getTotal()));
    }

    /** 复权口径与来源的汇总统计（用于页面顶部提示）。 */
    @SaCheckPermission("quant:adjusted:list")
    @Operation(summary = "复权行情汇总")
    @GetMapping("/summary")
    public R<List<Map<String, Object>>> summary() {
        return R.ok(adjustedMapper.selectList(new LambdaQueryWrapper<MarketBarAdjusted>()
                .select(MarketBarAdjusted::getAdjustFlag, MarketBarAdjusted::getSource,
                    MarketBarAdjusted::getTimeframe, MarketBarAdjusted::getBarTime))
            .stream()
            .collect(java.util.stream.Collectors.groupingBy(
                b -> b.getAdjustFlag() + "|" + b.getSource() + "|" + b.getTimeframe(),
                LinkedHashMap::new, java.util.stream.Collectors.toList()))
            .entrySet().stream().map(e -> {
                List<MarketBarAdjusted> v = e.getValue();
                String[] parts = e.getKey().split("\\|");
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("adjustFlag", parts[0]);
                m.put("source", parts[1]);
                m.put("timeframe", parts[2]);
                m.put("barCount", v.size());
                m.put("minBarDate", v.stream().map(MarketBarAdjusted::getBarTime).filter(java.util.Objects::nonNull)
                    .min(java.util.Comparator.naturalOrder()).map(t -> t.toLocalDate().toString()).orElse(null));
                m.put("maxBarDate", v.stream().map(MarketBarAdjusted::getBarTime).filter(java.util.Objects::nonNull)
                    .max(java.util.Comparator.naturalOrder()).map(t -> t.toLocalDate().toString()).orElse(null));
                return m;
            }).toList());
    }

    /** 触发腾讯前复权/后复权采集（落复权表，不影响不复权主表）。 */
    public record CollectRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "腾讯 symbol 不能为空") String symbol,
        @Pattern(regexp = "none|qfq|hfq", message = "复权口径仅支持 none/qfq/hfq") String adjust,
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate,
        @Min(1) @Max(640) Integer count) {
    }

    @SaCheckPermission("quant:adjusted:collect")
    @RepeatSubmit()
    @Log(title = "复权行情采集", businessType = BusinessType.INSERT)
    @Operation(summary = "触发复权采集（qfq/hfq 落复权表）")
    @PostMapping("/collect")
    public R<KlineCollectResult> collect(@Valid @RequestBody CollectRequest req) {
        String adjust = req.adjust() == null || req.adjust().isBlank() ? "qfq" : req.adjust();
        if ("none".equals(adjust)) {
            return R.fail("不经复权表：不复权数据请走 /api/quant/data/collect/tencent/kline");
        }
        return R.ok(klineCollectionService.collectTencent(req.instrumentCode(), req.exchangeCode(),
            req.symbol(), "DAY", adjust, req.begDate(), req.endDate(),
            req.count() == null ? 640 : req.count()));
    }

    /** 删除错误或过期的复权行（只删复权表，不触碰不复权主表）。 */
    @SaCheckPermission("quant:adjusted:remove")
    @Log(title = "复权行情删除", businessType = BusinessType.DELETE)
    @Operation(summary = "删除复权行（按标的+口径+来源+日期）")
    @DeleteMapping("/{pkId}")
    public R<Void> remove(@PathVariable Long pkId) {
        MarketBarAdjusted row = adjustedMapper.selectById(pkId);
        if (row == null) {
            return R.fail("复权行不存在：" + pkId);
        }
        adjustedMapper.deleteById(pkId);
        return R.ok();
    }

    private Long resolveInstrumentId(String code) {
        List<InstrumentEntity> hits = instrumentMapper.selectList(
            new LambdaQueryWrapper<InstrumentEntity>().eq(InstrumentEntity::getInstrumentCode, code));
        return hits.isEmpty() ? null : hits.get(0).getId();
    }
}
