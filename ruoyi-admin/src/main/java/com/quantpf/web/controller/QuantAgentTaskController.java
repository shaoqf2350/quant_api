package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.domain.bo.AgentTaskSubmitBo;
import com.quantpf.domain.vo.AgentRunDetailVo;
import com.quantpf.domain.vo.AgentRunVo;
import com.quantpf.research.agent.AgentTaskService;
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

import java.util.Map;

/**
 * 智能体分析（模块二《详设_2 代码落地指导文档》§2.1.4/§3.2.2：/api/quant/research/agent/**）。
 *
 * <p>多智能体深度分析入口：提交表单核心输入 ≤3 项（对象 + 研究问题 + 研究周期），
 * 经 Dify Workflow 触发 TradingAgents（用户永不直接触达 TA）；详情四 Tab 数据
 * （时间线/辩论记录/执行结果/校验处置）由 {@link AgentTaskService#getAgentRunDetail} 一次聚合返回。</p>
 *
 * @author QuantPF
 */
@Tag(name = "智能体分析", description = "TradingAgents 多智能体深度研究（经 Dify 编排）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/agent")
public class QuantAgentTaskController extends BaseController {

    private final AgentTaskService agentTaskService;

    /**
     * 分页查询智能体运行记录（历史任务列表：状态/角色完成度/耗时/Token）。
     */
    @SaCheckPermission("quant:research:agent:list")
    @Operation(summary = "分页查询智能体运行记录")
    @GetMapping("/page")
    public R<PageResult<AgentRunVo>> page(@RequestParam(required = false) String status,
                                          @RequestParam(required = false) String researchMode,
                                          PageQuery pageQuery) {
        return R.ok(agentTaskService.pageAgentRuns(status, researchMode, pageQuery));
    }

    /**
     * 提交多智能体深度分析（辩论模式路由 TRADING_AGENTS_DEBATE/RISK_DEBATE，agent_required=1）。
     */
    @SaCheckPermission("quant:research:agent:create")
    @RepeatSubmit()
    @Log(title = "智能体分析", businessType = BusinessType.INSERT)
    @Operation(summary = "提交多智能体深度分析任务")
    @PostMapping("/submit")
    public R<Long> submit(@Validated @RequestBody AgentTaskSubmitBo bo) {
        return R.ok(agentTaskService.submitAgentTask(bo));
    }

    /**
     * 智能体运行详情（run + 辩论记录按轮次排序 + 任务状态 + 通知记录，一次聚合返回）。
     */
    @SaCheckPermission("quant:research:agent:view")
    @Operation(summary = "查询智能体运行详情聚合")
    @GetMapping("/{pkId}")
    public R<AgentRunDetailVo> detail(@PathVariable Long pkId) {
        AgentRunDetailVo detail = agentTaskService.getAgentRunDetail(pkId);
        return detail == null ? R.fail("智能体运行记录不存在") : R.ok(detail);
    }

    /**
     * 取消智能体运行（未终结的 QUEUED/RUNNING 可取消，联动取消研究任务；请求体 {"reason":"..."} 可选）。
     */
    @SaCheckPermission("quant:research:agent:cancel")
    @Log(title = "智能体分析", businessType = BusinessType.UPDATE)
    @Operation(summary = "取消智能体运行")
    @PostMapping("/{pkId}/cancel")
    public R<Void> cancel(@PathVariable Long pkId, @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        agentTaskService.cancel(pkId, reason);
        return R.ok();
    }
}
