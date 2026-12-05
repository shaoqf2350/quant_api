package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.bo.ScreeningTriggerBo;
import com.quantpf.domain.vo.ScreeningRunVo;
import com.quantpf.research.screening.IScreeningService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.redis.annotation.RepeatSubmit;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 筛选运行（模块二《详设_2 代码落地指导文档》§2.2 控制器九组划分：/api/quant/research/screening/**）。
 *
 * <p>候选池页数据源：筛选运行列表（run_code/入口/时点/规则版本）与运行详情。
 * 权限码按 V1_20_0 种子归入候选池域（quant:research:candidate:*，无独立 screening 权限码）；
 * 触发按钮前端以 candidate:list 控制显隐，后端一致。重跑永远新建 Run 不覆写历史。</p>
 *
 * @author QuantPF
 */
@Tag(name = "筛选运行", description = "候选筛选运行触发与查询（模块二候选池域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/screening")
public class QuantScreeningController extends BaseController {

    private final IScreeningService screeningService;

    /**
     * 分页查询筛选运行（按筛选时点倒序）。
     */
    @SaCheckPermission("quant:research:candidate:list")
    @Operation(summary = "分页查询筛选运行")
    @GetMapping("/page")
    public R<PageResult<ScreeningRunVo>> page(@RequestParam(required = false) String entryType,
                                              @RequestParam(required = false) String status,
                                              PageQuery pageQuery) {
        return R.ok(screeningService.queryRunPage(entryType, status, pageQuery));
    }

    /**
     * 手动触发筛选（新建 ScreeningRun 异步执行，立即返回 runId；不覆写历史 Run）。
     */
    @SaCheckPermission("quant:research:candidate:list")
    @RepeatSubmit()
    @Log(title = "候选筛选", businessType = BusinessType.INSERT)
    @Operation(summary = "手动触发筛选")
    @PostMapping("/trigger")
    public R<Long> trigger(@Validated @RequestBody ScreeningTriggerBo bo) {
        return R.ok(screeningService.triggerScreening(bo));
    }

    /**
     * 查询筛选运行详情。
     */
    @SaCheckPermission(value = {"quant:research:candidate:view", "quant:research:candidate:list"}, mode = SaMode.OR)
    @Operation(summary = "查询筛选运行详情")
    @GetMapping("/{pkId}")
    public R<ScreeningRunVo> info(@PathVariable Long pkId) {
        ScreeningRunVo vo = screeningService.queryRunById(pkId);
        return vo == null ? R.fail("筛选运行不存在") : R.ok(vo);
    }
}
