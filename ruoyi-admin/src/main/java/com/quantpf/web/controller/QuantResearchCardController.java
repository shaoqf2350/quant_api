package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.bo.ReviewCommandBo;
import com.quantpf.domain.vo.ResearchCardDetailVo;
import com.quantpf.domain.vo.ResearchCardVo;
import com.quantpf.research.card.CardReviewService;
import com.quantpf.research.card.IResearchCardService;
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

import java.util.List;

/**
 * 研究决策卡（模块二《详设_2 代码落地指导文档》§2.2：/api/quant/research/card/**）。
 *
 * <p>三层披露详情一次聚合返回（card + claims + counterEvidences + reviews + handoff）；
 * 审核统一入口 {@link CardReviewService#review}（动作+理由必填+target_version 乐观锁，
 * 版本冲突 409 语义提示刷新）；版本链只增不改可回放。权限码按 V1_20_0 种子
 * card:list/view/confirm/reject/defer/override——审核动作由服务入口精确检查权限，
 * REQUEST_MORE 使用 defer、EXPIRE 使用 reject；持任意审核权限不能执行其他动作。</p>
 *
 * @author QuantPF
 */
@Tag(name = "研究决策卡", description = "研究卡三层披露详情、审核与版本历史（模块二研究卡域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/card")
public class QuantResearchCardController extends BaseController {

    private final IResearchCardService researchCardService;
    private final CardReviewService cardReviewService;

    /**
     * 分页查询研究卡（仅每个 card_code 的最新版本）。
     */
    @SaCheckPermission("quant:research:card:list")
    @Operation(summary = "分页查询研究卡")
    @GetMapping("/page")
    public R<PageResult<ResearchCardVo>> page(@RequestParam(required = false) String researchStatus,
                                              @RequestParam(required = false) String opportunityStatus,
                                              @RequestParam(required = false) String assetType,
                                              PageQuery pageQuery) {
        return R.ok(researchCardService.queryPage(researchStatus, opportunityStatus, assetType, pageQuery));
    }

    /**
     * 查询研究卡聚合详情（三层披露一次返回，避免前端串行请求）。
     */
    @SaCheckPermission(value = {"quant:research:card:view", "quant:research:card:list"}, mode = SaMode.OR)
    @Operation(summary = "查询研究卡聚合详情")
    @GetMapping("/{pkId}")
    public R<ResearchCardDetailVo> detail(@PathVariable Long pkId) {
        ResearchCardDetailVo detail = researchCardService.queryDetail(pkId);
        return detail == null ? R.fail("研究卡不存在") : R.ok(detail);
    }

    /**
     * 研究卡人工审核/覆盖（CONFIRM/REJECT/DEFER/REQUEST_MORE/OVERRIDE/EXPIRE，理由必填；
     * targetVersion 乐观锁不一致返回 409 语义，需刷新详情后重审）。
     */
    // 动态动作权限在 CardReviewService.review 入口统一执行，内部调用同样不能绕过。
    @RepeatSubmit()
    @Log(title = "研究卡审核", businessType = BusinessType.UPDATE)
    @Operation(summary = "研究卡人工审核/覆盖")
    @PostMapping("/{pkId}/review")
    public R<Void> review(@PathVariable Long pkId, @Validated @RequestBody ReviewCommandBo bo) {
        cardReviewService.review(pkId, bo);
        return R.ok();
    }

    /**
     * 查询研究卡版本历史（同 card_code 全部版本，card_version 升序）。
     */
    @SaCheckPermission(value = {"quant:research:card:view", "quant:research:card:list"}, mode = SaMode.OR)
    @Operation(summary = "查询研究卡版本历史")
    @GetMapping("/{pkId}/versions")
    public R<List<ResearchCardVo>> versions(@PathVariable Long pkId) {
        return R.ok(researchCardService.listVersions(pkId));
    }
}
