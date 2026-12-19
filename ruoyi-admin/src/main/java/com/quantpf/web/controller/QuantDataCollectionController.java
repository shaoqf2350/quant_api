package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.marketdata.collect.BarAggregationService;
import com.quantpf.marketdata.collect.KlineCollectResult;
import com.quantpf.marketdata.collect.KlineCollectionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * K 线数据源采集（《过渡期免费数据源接入方案_详细设计》§3.2）。
 *
 * <p>管理端同步采集：一次请求 = 一个标的 × 一个周期 × 一个日期窗口 × 一个来源。
 * 权限复用既有 {@code quant:kline:import}（与手工导入同权限档；专用 {@code quant:data:collect}
 * 随 P2 血缘工作包再引入）。</p>
 *
 * <p>两个来源的代码口径不同，必须显式传入各自平台的 symbol，服务端不猜测映射：
 * 东财 secid 如 {@code 1.600000}（A股）、{@code 113.rbm}（期货主连）；
 * 新浪 symbol 如 {@code sh600000}/{@code sz000333}（A股）、{@code RB0}/{@code AU0}（期货主连）。
 * <b>文华风格 {@code RB9999}/{@code RB8888} 新浪不支持</b>（实测返回 null），
 * 仅作为本系统内部 instrument_code 身份。</p>
 */
@Tag(name = "K线数据源采集", description = "过渡期免费数据源（新浪/东财）K线采集：同步单窗口，幂等入库，来源与快照留痕")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/data/collect")
public class QuantDataCollectionController extends BaseController {

    private final KlineCollectionService klineCollectionService;
    private final BarAggregationService barAggregationService;

    /** 通用请求字段（两个来源共用）。 */
    public record BaseRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "周期不能为空")
        @Pattern(regexp = "DAY|WEEK|MONTH", message = "周期仅支持 DAY/WEEK/MONTH") String timeframe,
        @Pattern(regexp = "0|1|2", message = "复权仅支持 0 不复权 / 1 前复权 / 2 后复权") String adjust,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate) {
    }

    /** 东财请求：需 secid。 */
    public record EastmoneyRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "东财 secid 不能为空") String secid,
        @NotBlank(message = "周期不能为空")
        @Pattern(regexp = "DAY|WEEK|MONTH", message = "周期仅支持 DAY/WEEK/MONTH") String timeframe,
        @Pattern(regexp = "0|1|2", message = "复权仅支持 0/1/2") String adjust,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate) {
    }

    /** 新浪请求：需 symbol；dataLen 仅 A 股生效（新浪日线接口单次条数上限约 1023）。 */
    public record SinaRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "新浪 symbol 不能为空（A股 sh600000/sz000333，期货 RB0/AU0）") String symbol,
        @NotBlank(message = "周期不能为空")
        @Pattern(regexp = "DAY", message = "新浪过渡期仅支持 DAY 周期") String timeframe,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate,
        @Min(value = 1, message = "dataLen 至少为 1")
        @Max(value = 1023, message = "新浪日线条数上限 1023，请用更小窗口或分批回补") Integer dataLen) {
    }

    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit()
    @Log(title = "K线采集-东财", businessType = BusinessType.INSERT)
    @Operation(summary = "东财K线采集（同步单窗口）")
    @PostMapping("/eastmoney/kline")
    public R<KlineCollectResult> collectEastmoney(@Valid @RequestBody EastmoneyRequest request) {
        int adjust = request.adjust() == null || request.adjust().isBlank() ? 0 : Integer.parseInt(request.adjust());
        return R.ok(klineCollectionService.collectEastmoney(request.instrumentCode(), request.exchangeCode(),
            request.secid(), request.timeframe(), adjust, request.begDate(), request.endDate()));
    }

    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit()
    @Log(title = "K线采集-新浪", businessType = BusinessType.INSERT)
    @Operation(summary = "新浪K线采集（同步单窗口；期货主连/A股日线）")
    @PostMapping("/sina/kline")
    public R<KlineCollectResult> collectSina(@Valid @RequestBody SinaRequest request) {
        int dataLen = request.dataLen() == null ? 1023 : request.dataLen();
        return R.ok(klineCollectionService.collectSina(request.instrumentCode(), request.exchangeCode(),
            request.symbol(), request.timeframe(), request.begDate(), request.endDate(), dataLen));
    }

    /** 腾讯请求：需 symbol 与复权口径（前复权/后复权补充源）。 */
    public record TencentRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "腾讯 symbol 不能为空（A股 sh600000/sz000333）") String symbol,
        @Pattern(regexp = "DAY", message = "腾讯补充源仅支持 DAY 周期") String timeframe,
        @NotBlank(message = "复权口径不能为空")
        @Pattern(regexp = "none|qfq|hfq", message = "复权口径仅支持 none/qfq/hfq") String adjust,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate,
        @Min(value = 1, message = "count 至少为 1")
        @Max(value = 640, message = "单次最多 640 根，请分批") Integer count) {
    }

    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit()
    @Log(title = "K线采集-腾讯", businessType = BusinessType.INSERT)
    @Operation(summary = "腾讯K线采集（A股前/后复权补充）")
    @PostMapping("/tencent/kline")
    public R<KlineCollectResult> collectTencent(@Valid @RequestBody TencentRequest request) {
        int count = request.count() == null ? 640 : request.count();
        String tf = request.timeframe() == null || request.timeframe().isBlank() ? "DAY" : request.timeframe();
        return R.ok(klineCollectionService.collectTencent(request.instrumentCode(), request.exchangeCode(),
            request.symbol(), tf, request.adjust(), request.begDate(), request.endDate(), count));
    }

    /** 周/月线派生聚合请求（P6/P8）。 */
    public record AggregateRequest(
        @NotBlank(message = "标的代码不能为空") String instrumentCode,
        String exchangeCode,
        @NotBlank(message = "源日线来源不能为空（如 SINA）") String source,
        @NotBlank(message = "派生周期不能为空")
        @Pattern(regexp = "WEEK|MONTH", message = "派生周期仅支持 WEEK/MONTH") String timeframe,
        @NotBlank(message = "起始日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "起始日期格式应为 yyyyMMdd") String begDate,
        @NotBlank(message = "结束日期不能为空")
        @Pattern(regexp = "\\d{8}", message = "结束日期格式应为 yyyyMMdd") String endDate) {
    }

    /**
     * 由日线聚合周/月线。派生行 source 记作 {@code <来源>#DERIVED}，
     * 与来源原生周/月线可机器区分，不得混作同一口径。
     */
    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit()
    @Log(title = "K线派生聚合", businessType = BusinessType.INSERT)
    @Operation(summary = "日线聚合周/月线（DERIVED_FROM_DAILY）")
    @PostMapping("/aggregate")
    public R<BarAggregationService.AggregateResult> aggregate(@Valid @RequestBody AggregateRequest request) {
        return R.ok(barAggregationService.aggregate(request.instrumentCode(), request.exchangeCode(),
            request.source(), request.timeframe(), request.begDate(), request.endDate()));
    }

    /** 断点续跑请求（P3）：只需给任务ID，窗口由任务自身的 coverage 推出。 */
    public record ResumeRequest(
        @NotNull(message = "采集任务ID不能为空") Long taskId) {
    }

    /**
     * 断点续跑：从任务已成功落库的最后一根 K 线之后继续采集。
     *
     * <p>之所以只给 {@code taskId}：原始窗口（标的/来源/周期/起止日）在任务表
     * {@code request_params} 里已完整保存，让调用方再填一遍反而容易填错、与原始窗口不一致。
     * 窗口计算见 {@code KlineResumePlanner}（纯函数，有单测）。</p>
     */
    @SaCheckPermission("quant:kline:import")
    @RepeatSubmit()
    @Log(title = "K线断点续跑", businessType = BusinessType.INSERT)
    @Operation(summary = "断点续跑（从已成功最后一根K线之后继续）")
    @PostMapping("/resume")
    public R<KlineCollectResult> resume(@Valid @RequestBody ResumeRequest request) {
        return R.ok(klineCollectionService.resumeTask(request.taskId()));
    }
}
