package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.vo.AiResearchDraftVo;
import com.quantpf.domain.vo.ResearchTaskVo;
import com.quantpf.domain.vo.TaskTimelineVo;
import com.quantpf.research.service.IResearchService;
import com.quantpf.research.task.IResearchTaskService;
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
import java.util.Map;

/**
 * 研究任务（模块二《详设_2 代码落地指导文档》§2.1.4：/api/quant/research/task/**）。
 *
 * <p>自 {@code QuantResearchController} 拆分而来（拆分依据：指导文档 §2.2 控制器九组划分，
 * 任务域独立为 QuantResearchTaskController）；旧页兼容：列表/创建权限同时接受
 * quant:news:* 旧权限码（SaMode.OR）。草稿查询与 legacy 提交仍复用旧 {@link IResearchService}。</p>
 *
 * @author QuantPF
 */
@Tag(name = "研究任务", description = "研究任务创建、时间线、重试与取消（模块二任务域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/task")
public class QuantResearchTaskController extends BaseController {

    private final IResearchTaskService researchTaskService;
    private final IResearchService researchService;

    /**
     * 分页查询研究任务（兼容旧新闻研究页 quant:news:list）。
     */
    @SaCheckPermission(value = {"quant:news:list", "quant:research:task:list"}, mode = SaMode.OR)
    @Operation(summary = "分页查询研究任务")
    @GetMapping("/page")
    public R<PageResult<ResearchTaskVo>> page(@RequestParam(required = false) String status,
                                              @RequestParam(required = false) String taskType,
                                              @RequestParam(required = false) String researchPeriod,
                                              PageQuery pageQuery) {
        return R.ok(researchTaskService.queryTaskPage(status, taskType, researchPeriod, pageQuery));
    }

    /**
     * 创建研究任务（引导式 ≤3 项输入；8 项前置检查不足置 WAITING_FOR_INPUT）。
     */
    @SaCheckPermission(value = {"quant:research:task:create", "quant:news:reanalyze"}, mode = SaMode.OR)
    @RepeatSubmit()
    @Log(title = "研究任务", businessType = BusinessType.INSERT)
    @Operation(summary = "创建研究任务")
    @PostMapping
    public R<Long> create(@Validated @RequestBody ResearchTaskBo bo) {
        return R.ok(researchTaskService.createTask(bo));
    }

    /**
     * 查询研究任务详情。
     */
    @SaCheckPermission(value = {"quant:research:task:list", "quant:news:view"}, mode = SaMode.OR)
    @Operation(summary = "查询研究任务详情")
    @GetMapping("/{pkId}")
    public R<ResearchTaskVo> info(@PathVariable Long pkId) {
        ResearchTaskVo vo = researchTaskService.queryTaskById(pkId);
        return vo == null ? R.fail("研究任务不存在") : R.ok(vo);
    }

    /**
     * 查询任务执行时间线（task + runs + invocation + agentRun 一次聚合返回）。
     */
    @SaCheckPermission(value = {"quant:research:task:list", "quant:news:view"}, mode = SaMode.OR)
    @Operation(summary = "查询任务执行时间线聚合")
    @GetMapping("/{pkId}/timeline")
    public R<TaskTimelineVo> timeline(@PathVariable Long pkId) {
        return R.ok(researchTaskService.queryTimeline(pkId));
    }

    /**
     * 查询任务下的 AI 草稿列表（复用旧研究链服务，AI 草稿醒目标识由前端渲染）。
     */
    @SaCheckPermission(value = {"quant:research:task:list", "quant:news:view"}, mode = SaMode.OR)
    @Operation(summary = "查询任务下的 AI 草稿列表")
    @GetMapping("/{pkId}/draft")
    public R<List<AiResearchDraftVo>> draft(@PathVariable Long pkId) {
        return R.ok(researchService.listDraftByTask(pkId));
    }

    /**
     * 提交任务给 Dify/TradingAgents（legacy 兼容路径：旧新闻研究链同步执行）。
     */
    @SaCheckPermission(value = {"quant:news:reanalyze", "quant:research:task:create"}, mode = SaMode.OR)
    @RepeatSubmit()
    @Log(title = "研究任务", businessType = BusinessType.UPDATE)
    @Operation(summary = "提交任务分析（legacy 兼容）")
    @PostMapping("/{pkId}/submit")
    public R<Void> submit(@PathVariable Long pkId) {
        researchService.submitTask(pkId);
        return R.ok();
    }

    /**
     * 手动重试（校验 RETRYABLE/FAILED + retry_count &lt; max_retry；重试新建 run_no）。
     */
    @SaCheckPermission("quant:research:task:retry")
    @RepeatSubmit()
    @Log(title = "研究任务", businessType = BusinessType.UPDATE)
    @Operation(summary = "手动重试研究任务")
    @PostMapping("/{pkId}/retry")
    public R<Void> retry(@PathVariable Long pkId) {
        researchTaskService.retryTask(pkId);
        return R.ok();
    }

    /**
     * 取消任务（状态机校验；请求体 {"reason":"..."} 可选）。
     */
    @SaCheckPermission("quant:research:task:cancel")
    @Log(title = "研究任务", businessType = BusinessType.UPDATE)
    @Operation(summary = "取消研究任务")
    @PostMapping("/{pkId}/cancel")
    public R<Void> cancel(@PathVariable Long pkId, @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        researchTaskService.cancelTask(pkId, reason);
        return R.ok();
    }
}
