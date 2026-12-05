package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.domain.bo.ClaimVerifyBo;
import com.quantpf.domain.vo.ResearchClaimVo;
import com.quantpf.research.fact.ClaimService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.core.domain.R;
import org.dromara.common.log.annotation.Log;
import org.dromara.common.log.enums.BusinessType;
import org.dromara.common.mybatis.core.page.PageQuery;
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
 * 事实与证据（模块二《详设_2 代码落地指导文档》§2.1.4：/api/quant/research/claim/**）。
 *
 * <p>主张列表（核验状态筛选）+ 详情（原文引用对照/证据链）+ 人工核验操作
 * （通过/冲突/退回等，理由必填；状态推进唯一写入口在服务层，转移表校验）。</p>
 *
 * @author QuantPF
 */
@Tag(name = "事实与证据", description = "事实主张查询与人工核验（研究链事实层）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/claim")
public class QuantResearchChainController extends BaseController {

    private final ClaimService claimService;
    private final com.quantpf.research.chain.ThesisService thesisService;
    private final com.quantpf.research.chain.CounterEvidenceService counterEvidenceService;

    public record ThesisReviewCommand(@jakarta.validation.constraints.NotNull Integer targetVersion,
                                      @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 1000) String reason) {}
    public record CounterResponseCommand(@jakarta.validation.constraints.NotBlank String expectedStatus,
                                         @jakarta.validation.constraints.NotBlank String responseStatus,
                                         @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 500) String reason) {}

    @SaCheckPermission("quant:research:claim:list")
    @GetMapping("/thesis/page")
    public R<PageResult<com.quantpf.domain.vo.ResearchThesisVo>> theses(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) Long researchTaskId, PageQuery pageQuery) {
        return R.ok(thesisService.queryPage(status, researchTaskId, pageQuery));
    }

    @SaCheckPermission("quant:research:claim:verify")
    @Log(title = "解释审核生效", businessType = BusinessType.UPDATE)
    @PostMapping("/thesis/{pkId}/activate")
    public R<Void> activateThesis(@PathVariable Long pkId, @Validated @RequestBody ThesisReviewCommand command) {
        thesisService.activate(pkId, command.targetVersion(), command.reason());
        return R.ok();
    }

    @SaCheckPermission("quant:research:claim:list")
    @GetMapping("/counter/page")
    public R<PageResult<com.quantpf.domain.vo.ResearchCounterEvidenceVo>> counters(
            @RequestParam(required = false) Long thesisId,
            @RequestParam(required = false) String responseStatus, PageQuery pageQuery) {
        return R.ok(counterEvidenceService.queryPage(thesisId, responseStatus, pageQuery));
    }

    @SaCheckPermission("quant:research:claim:verify")
    @Log(title = "反方研究响应", businessType = BusinessType.UPDATE)
    @PostMapping("/counter/{pkId}/respond")
    public R<Void> respondCounter(@PathVariable Long pkId, @Validated @RequestBody CounterResponseCommand command) {
        counterEvidenceService.respond(pkId, command.expectedStatus(), command.responseStatus(), command.reason());
        return R.ok();
    }

    /**
     * 分页查询事实主张（列表不带证据明细，防 N+1）。
     */
    @SaCheckPermission("quant:research:claim:list")
    @Operation(summary = "分页查询事实主张")
    @GetMapping("/page")
    public R<PageResult<ResearchClaimVo>> page(@RequestParam(required = false) String verificationStatus,
                                               @RequestParam(required = false) Long researchTaskId,
                                               PageQuery pageQuery) {
        return R.ok(claimService.queryPage(verificationStatus, researchTaskId, pageQuery));
    }

    /**
     * 查询事实主张详情（含证据关联，一次聚合返回）。
     */
    @SaCheckPermission("quant:research:claim:list")
    @Operation(summary = "查询事实主张详情（含证据链）")
    @GetMapping("/{pkId}")
    public R<ResearchClaimVo> detail(@PathVariable Long pkId) {
        ResearchClaimVo vo = claimService.queryDetail(pkId);
        return vo == null ? R.fail("事实主张不存在") : R.ok(vo);
    }

    /**
     * 人工核验（VERIFIED/CONFLICTED/REVISED/INVALIDATED 等，理由必填留痕；
     * REVISED/INVALIDATED 触发 FactRevisedEvent 失效传播）。
     */
    @SaCheckPermission("quant:research:claim:verify")
    @Log(title = "事实核验", businessType = BusinessType.UPDATE)
    @Operation(summary = "人工核验事实主张")
    @PostMapping("/{pkId}/verify")
    public R<Void> verify(@PathVariable Long pkId, @Validated @RequestBody ClaimVerifyBo bo) {
        claimService.verify(pkId, bo);
        return R.ok();
    }
}
