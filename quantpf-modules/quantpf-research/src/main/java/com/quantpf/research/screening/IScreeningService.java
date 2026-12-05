package com.quantpf.research.screening;

import com.quantpf.domain.bo.ScreeningTriggerBo;
import com.quantpf.domain.vo.CandidateAssessmentVo;
import com.quantpf.domain.vo.ScreeningRunVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

/**
 * 筛选服务（《详设_2 落地指导》§2.3 ScreeningOrchestrator：路由入口策略、固定范围/规则版本/时点）。
 *
 * <p>边界：不覆写历史 Run（重跑永远新建）；控制器只调本服务，不直接操作多服务。</p>
 *
 * @author QuantPF
 */
public interface IScreeningService {

    /**
     * 触发筛选：新建 ScreeningRun（RUNNING）并按入口路由策略，异步执行，立即返回 runId。
     *
     * @param bo 触发参数（entryType 必填；assetScope/triggerSource 可选）
     * @return 新建的运行主键
     */
    Long triggerScreening(ScreeningTriggerBo bo);

    /**
     * 分页查询筛选运行（按筛选时点倒序）。
     *
     * @param entryType 入口过滤（可空）
     * @param status    状态过滤（可空）
     * @param pageQuery 分页参数
     */
    PageResult<ScreeningRunVo> queryRunPage(String entryType, String status, PageQuery pageQuery);

    /**
     * 查询筛选运行详情。
     *
     * @param pkId 运行主键
     * @return 运行视图；不存在返回 null
     */
    ScreeningRunVo queryRunById(Long pkId);

    /**
     * 分页查询候选评估（run 详情：入选排序/淘汰清单+原因码）。
     *
     * @param screeningRunId 运行主键过滤（可空）
     * @param resultType     结果类型过滤（可空）
     * @param pageQuery      分页参数
     */
    PageResult<CandidateAssessmentVo> queryAssessmentPage(Long screeningRunId, String resultType, PageQuery pageQuery);

    /**
     * 查询候选评估详情（含 9 项硬门禁逐项结果与四维评分明细）。
     *
     * @param pkId 评估主键
     * @return 评估视图；不存在返回 null
     */
    CandidateAssessmentVo queryAssessmentById(Long pkId);
}
