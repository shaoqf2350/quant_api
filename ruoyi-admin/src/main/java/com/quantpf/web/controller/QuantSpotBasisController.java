package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.marketdata.spot.SpotBasisInventoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 现货 / 基差 / 库存控制器（P13）。
 *
 * <p>口径必须让使用者一眼看清，否则基差很容易被误读：</p>
 * <ul>
 *   <li>{@code basis = spotPrice - futuresPrice}（正=现货升水，负=现货贴水）；</li>
 *   <li>现货价<b>没有</b>自动来源，由 {@code /price} 手工录入；未录入时基差为 <b>NULL</b>（不是 0）；</li>
 *   <li>仓单单位是<b>张</b>，不换算成吨（各品种每张吨数不同）。</li>
 * </ul>
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/market/spot")
public class QuantSpotBasisController extends BaseController {

    private final SpotBasisInventoryService spotService;

    /** 采集请求。 */
    public record CollectRequest(String tradeDate) {
    }

    /**
     * 采集郑商所仓单日报并落库（幂等，可重复跑）。
     *
     * <p>当前只支持郑商所：上期所仓单接口路径未探明（多个候选均 404），
     * 大商所官网 412 反爬。因此不覆盖这两家，也不假装覆盖。</p>
     */
    @SaCheckPermission("quant:market:edit")
    @RepeatSubmit
    @Log(title = "现货仓单采集", businessType = BusinessType.INSERT)
    @Operation(summary = "采集郑商所仓单日报（幂等）")
    @PostMapping("/collect/czce")
    public R<SpotBasisInventoryService.CollectResult> collectCzce(
        @Valid @RequestBody(required = false) CollectRequest request) {
        String tradeDate = request == null ? null : request.tradeDate();
        return R.ok(spotService.collectCzceWarehouseReceipt(tradeDate));
    }

    /** 手工录现货价请求。 */
    public record SpotPriceRequest(
        @NotBlank(message = "品种代码不能为空") String product,
        @NotBlank(message = "交易日不能为空") String tradeDate,
        @NotNull(message = "现货价不能为空")
        @DecimalMin(value = "0.0", inclusive = false, message = "现货价必须大于 0") BigDecimal spotPrice) {
    }

    /**
     * 录入现货价并重算基差。
     *
     * <p>现货价没有可靠的公开自动源，必须由人给。录入后立即按
     * {@code basis = spot - futures} 更新该行，无需再采集一次。</p>
     */
    @SaCheckPermission("quant:market:edit")
    @RepeatSubmit
    @Log(title = "现货价录入", businessType = BusinessType.UPDATE)
    @Operation(summary = "录入现货价并重算基差")
    @PostMapping("/price")
    public R<SpotBasisInventoryService.BasisResult> setSpotPrice(
        @Valid @RequestBody SpotPriceRequest request) {
        return R.ok(spotService.setSpotPrice(request.product(), request.tradeDate(), request.spotPrice()));
    }

    /** 查询现货/基差/仓单列表。 */
    @SaCheckPermission("quant:market:view")
    @Operation(summary = "分页查询现货价/基差/仓单")
    @GetMapping("/list")
    public R<Map<String, Object>> list(@RequestParam(required = false) String product,
                                       @RequestParam(required = false) String tradeDateStart,
                                       @RequestParam(required = false) String tradeDateEnd,
                                       @RequestParam(defaultValue = "1") int pageNum,
                                       @RequestParam(defaultValue = "20") int pageSize) {
        return R.ok(spotService.query(product, tradeDateStart, tradeDateEnd, pageNum, pageSize));
    }
}
