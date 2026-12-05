package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.bo.BriefWithdrawBo;
import com.quantpf.domain.vo.ResearchNewsBriefVo;
import com.quantpf.research.brief.INewsBriefService;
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
 * 每日速递（模块二《详设_2 代码落地指导文档》§2.2/§3.2.1：/api/quant/research/brief/**）。
 *
 * <p>速递页数据源（列表+详情抽屉+发布/撤回）。发布前置：参考链接真实性校验通过
 * （AI 不得自创链接，虚构即 QPF-RESEARCH-008 拒绝发布）；撤回理由必填写 ResearchReview 留痕。
 * 无 quant:research:brief:publish 权限的普通用户由服务层强制只见 PUBLISHED（§2.7 场景 25）。
 * 权限码按 V1_20_0 种子 brief:list/view/publish。</p>
 *
 * @author QuantPF
 */
@Tag(name = "每日速递", description = "AI 结构化每日速递的查询、发布与撤回（模块二速递域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/brief")
public class QuantNewsBriefController extends BaseController {

    private final INewsBriefService newsBriefService;

    /**
     * 分页查询每日速递（无发布权限强制 publishStatus=PUBLISHED）。
     */
    @SaCheckPermission("quant:research:brief:list")
    @Operation(summary = "分页查询每日速递")
    @GetMapping("/page")
    public R<PageResult<ResearchNewsBriefVo>> page(@RequestParam(required = false) String briefDate,
                                                   @RequestParam(required = false) String category,
                                                   @RequestParam(required = false) String publishStatus,
                                                   PageQuery pageQuery) {
        return R.ok(newsBriefService.queryPage(briefDate, category, publishStatus, pageQuery));
    }

    /**
     * 查询速递详情（社区讨论内容由前端强制标注「观点线索（D级）」）。
     */
    @SaCheckPermission(value = {"quant:research:brief:view", "quant:research:brief:list"}, mode = SaMode.OR)
    @Operation(summary = "查询速递详情")
    @GetMapping("/{pkId}")
    public R<ResearchNewsBriefVo> info(@PathVariable Long pkId) {
        ResearchNewsBriefVo vo = newsBriefService.queryById(pkId);
        return vo == null ? R.fail("速递不存在或无权查看") : R.ok(vo);
    }

    /**
     * 发布速递（校验通过才可发布；发布后触发 BRIEF_PUBLISHED 通知）。
     */
    @SaCheckPermission("quant:research:brief:publish")
    @RepeatSubmit()
    @Log(title = "每日速递", businessType = BusinessType.UPDATE)
    @Operation(summary = "发布速递")
    @PostMapping("/{pkId}/publish")
    public R<Void> publish(@PathVariable Long pkId) {
        newsBriefService.publish(pkId);
        return R.ok();
    }

    /**
     * 撤回速递（PUBLISHED → WITHDRAWN，理由必填留痕）。
     */
    @SaCheckPermission("quant:research:brief:publish")
    @Log(title = "每日速递", businessType = BusinessType.UPDATE)
    @Operation(summary = "撤回速递")
    @PostMapping("/{pkId}/withdraw")
    public R<Void> withdraw(@PathVariable Long pkId, @Validated @RequestBody BriefWithdrawBo bo) {
        newsBriefService.withdraw(pkId, bo.getReason());
        return R.ok();
    }
}
