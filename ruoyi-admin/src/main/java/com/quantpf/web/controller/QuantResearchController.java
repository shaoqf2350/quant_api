package com.quantpf.web.controller;

import cn.dev33.satoken.annotation.SaCheckPermission;
import com.quantpf.domain.vo.EventEvidenceVo;
import com.quantpf.domain.vo.ResearchEventVo;
import com.quantpf.domain.vo.ResearchMaterialVo;
import com.quantpf.research.service.IResearchService;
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

import java.util.List;

/**
 * 新闻研究链（《详设_1 §10》：研究事件 / 证据 / 材料清单）。
 *
 * <p>拆分说明（《详设_2 代码落地指导文档》§2.2：控制器按九组业务域拆分）：
 * 原 /task/** 五个端点（分页/创建/详情/提交/草稿）已迁移至
 * {@link QuantResearchTaskController}（/api/quant/research/task/**，含时间线/重试/取消），
 * 避免同路径映射冲突；本控制器保留 /event/** 与 /material/** 兼容既有前端页面。</p>
 *
 * @author QuantPF
 */
@Tag(name = "新闻研究链", description = "研究事件、证据链与研究材料清单")
@Validated
@RequiredArgsConstructor
@RestController
@RequestMapping("/api/quant/research")
public class QuantResearchController extends BaseController {

    private final IResearchService researchService;

    /**
     * 分页查询研究事件。
     */
    @SaCheckPermission("quant:news:list")
    @Operation(summary = "分页查询研究事件")
    @GetMapping("/event/page")
    public R<PageResult<ResearchEventVo>> eventPage(@RequestParam(required = false) String status,
                                                    @RequestParam(required = false) String subjectType,
                                                    PageQuery pageQuery) {
        return R.ok(researchService.queryEventPage(status, subjectType, pageQuery));
    }

    /**
     * 查询研究事件详情。
     */
    @SaCheckPermission("quant:news:view")
    @Operation(summary = "查询研究事件详情")
    @GetMapping("/event/{pkId}")
    public R<ResearchEventVo> eventInfo(@PathVariable Long pkId) {
        return R.ok(researchService.queryEventById(pkId));
    }

    /**
     * 查询事件证据链。
     */
    @SaCheckPermission("quant:news:view")
    @Operation(summary = "查询事件证据链")
    @GetMapping("/event/{pkId}/evidence")
    public R<List<EventEvidenceVo>> listEvidence(@PathVariable Long pkId) {
        return R.ok(researchService.listEvidenceByEvent(pkId));
    }

    @SaCheckPermission("quant:news:view")
    @GetMapping("/material/{pkId}")
    public R<ResearchMaterialVo> materialInfo(@PathVariable Long pkId) {
        return R.ok(researchService.queryMaterialById(pkId));
    }

    /**
     * 分页查询研究材料清单（原始快照，供创建研究任务时勾选）。
     */
    @SaCheckPermission("quant:news:list")
    @Operation(summary = "分页查询研究材料清单")
    @GetMapping("/material/page")
    public R<PageResult<ResearchMaterialVo>> materialPage(@RequestParam(required = false) String keyword,
        @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime publishedAtStart,
        @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE_TIME) java.time.LocalDateTime publishedAtEnd,
        PageQuery pageQuery) {
        return R.ok(researchService.queryMaterialPage(keyword, publishedAtStart, publishedAtEnd, pageQuery));
    }
}
