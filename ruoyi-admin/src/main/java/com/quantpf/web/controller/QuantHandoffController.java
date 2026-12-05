package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import cn.dev33.satoken.annotation.SaMode;
import com.quantpf.domain.vo.CandidateHandoffVo;
import com.quantpf.research.handoff.ICandidateHandoffService;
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
 * 候选交接（模块二《详设_2 代码落地指导文档》§2.2：/api/quant/research/handoff/**）。
 *
 * <p>交接记录页数据源：交接状态列表（HANDOFF_x 状态/回执时间/拒绝原因）+ 关联卡片跳转。
 * 交接只读查询——创建由研究卡 CONFIRM 审核链内部触发（幂等），不暴露写端点；
 * 候选只交接模块三，不得直达订单（铁律）。权限码按 V1_20_0 种子 handoff:list/view。</p>
 *
 * @author QuantPF
 */
@Tag(name = "候选交接", description = "研究候选交接模块三的记录查询（模块二交接域）")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research/handoff")
public class QuantHandoffController extends BaseController {

    private final ICandidateHandoffService candidateHandoffService;

    /**
     * 分页查询交接记录（按创建时间倒序）。
     */
    @SaCheckPermission("quant:research:handoff:list")
    @Operation(summary = "分页查询候选交接记录")
    @GetMapping("/page")
    public R<PageResult<CandidateHandoffVo>> page(@RequestParam(required = false) String status,
                                                  @RequestParam(required = false) Long cardId,
                                                  PageQuery pageQuery) {
        return R.ok(candidateHandoffService.queryPage(status, cardId, pageQuery));
    }

    /**
     * 查询交接详情。
     */
    @SaCheckPermission(value = {"quant:research:handoff:view", "quant:research:handoff:list"}, mode = SaMode.OR)
    @Operation(summary = "查询候选交接详情")
    @GetMapping("/{pkId}")
    public R<CandidateHandoffVo> info(@PathVariable Long pkId) {
        CandidateHandoffVo vo = candidateHandoffService.queryById(pkId);
        return vo == null ? R.fail("交接记录不存在") : R.ok(vo);
    }
}
