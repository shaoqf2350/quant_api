package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.marketdata.catalog.FutureProductDiscoveryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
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

import java.util.List;

/**
 * 全期货品种目录控制器（P11）。
 *
 * <p>两步式：先 {@code /discover} 看「市面有哪些品种、库里缺哪些」，人工确认后再
 * {@code /register} 登记。之所以不合并成一步自动登记：品种上新是低频事件，
 * 而误登记会污染名录并影响加权合成，多一次人工确认值得。</p>
 */
@Slf4j
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/instrument/future")
public class QuantFutureCatalogController extends BaseController {

    private final FutureProductDiscoveryService discoveryService;

    /**
     * 发现各交易所当日全部品种，并与库内已登记品种做差集（只读）。
     *
     * @param tradeDate 可选，yyyyMMdd；空则取最近工作日
     */
    @SaCheckPermission("quant:instrument:sync")
    @Operation(summary = "发现全期货品种并与库内做差集（只读）")
    @GetMapping("/discover")
    public R<FutureProductDiscoveryService.DiscoveryReport> discover(
        @RequestParam(required = false) String tradeDate) {
        return R.ok(discoveryService.discover(tradeDate));
    }

    /** 登记请求。 */
    public record RegisterRequest(
        @NotEmpty(message = "品种清单不能为空") List<String> products,
        String tradeDate) {
    }

    /**
     * 登记指定品种的 9999 主连与 8888 加权标的（幂等，已存在跳过）。
     *
     * <p>交易所由当日行情反查确定，不接受调用方指定——避免「把 RB 登记成 DCE」这类错误。</p>
     */
    @SaCheckPermission("quant:instrument:sync")
    @RepeatSubmit
    @Log(title = "期货品种登记", businessType = BusinessType.INSERT)
    @Operation(summary = "登记期货品种（9999主连 + 8888加权，幂等）")
    @PostMapping("/register")
    public R<FutureProductDiscoveryService.RegisterResult> register(
        @Valid @RequestBody RegisterRequest request) {
        return R.ok(discoveryService.register(request.products(), request.tradeDate()));
    }
}
