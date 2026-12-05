package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.vo.CandidateAssessmentVo;
import com.quantpf.research.screening.IScreeningService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.mybatis.core.page.PageQuery;
import org.dromara.common.web.core.BaseController;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 候选评估（模块二《详设_2 代码落地指导文档》§2.2：/api/quant/research/candidate/**）。
 *
 * <p>候选池页明细数据源：入选排序/淘汰清单+原因码，详情含 9 项硬门禁逐项结果与
 * 四维评分明细（研究分满分 70，不当总分）。权限码按 V1_20_0 种子 candidate:list/view。</p>
 *
 * @author QuantPF
 */
@Tag(name = "候选评估", description = "筛选运行的候选评估明细与门禁/评分详情（模块二候选池域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/candidate")
public class QuantCandidateController extends BaseController {

    private final IScreeningService screeningService;

    /**
     * 分页查询候选评估（run 详情：入选排序/淘汰清单+原因码）。
     */
    @SaCheckPermission("quant:research:candidate:list")
    @Operation(summary = "分页查询候选评估")
    @GetMapping("/page")
    public R<PageResult<CandidateAssessmentVo>> page(@RequestParam(required = false) Long screeningRunId,
                                                     @RequestParam(required = false) String resultType,
                                                     PageQuery pageQuery) {
        return R.ok(screeningService.queryAssessmentPage(screeningRunId, resultType, pageQuery));
    }

    /**
     * 查询候选评估详情（含 9 项硬门禁逐项结果与四维评分明细）。
     */
    @SaCheckPermission(value = {"quant:research:candidate:view", "quant:research:candidate:list"}, mode = SaMode.OR)
    @Operation(summary = "查询候选评估详情")
    @GetMapping("/{pkId}")
    public R<CandidateAssessmentVo> info(@PathVariable Long pkId) {
        CandidateAssessmentVo vo = screeningService.queryAssessmentById(pkId);
        return vo == null ? R.fail("候选评估不存在") : R.ok(vo);
    }
}
