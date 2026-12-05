package com.quantpf.research.task;

import com.quantpf.domain.bo.ResearchTaskBo;
import com.quantpf.domain.vo.ResearchTaskVo;
import com.quantpf.domain.vo.TaskTimelineVo;
import org.dromara.common.core.domain.PageResult;
import org.dromara.common.mybatis.core.page.PageQuery;

/**
 * 研究任务服务（《详设_2 代码落地指导文档》§2.3 ResearchTaskAppService 任务域 Facade）。
 *
 * <p>职责：创建前 8 项检查（v1 务实版）、快照引用冻结、幂等、入队、取消/重试（状态机校验）、
 * 详情/分页/时间线聚合。<strong>不做研究计算、不直调模型</strong>（执行编排在 ResearchTaskExecutor）。</p>
 *
 * @author QuantPF
 */
public interface IResearchTaskService {

    /**
     * 创建研究任务（引导式 Bo，8 项前置检查；材料/身份不足置 WAITING_FOR_INPUT）。
     *
     * @param bo 创建表单
     * @return 任务主键（幂等命中返回既有任务主键）
     */
    Long createTask(ResearchTaskBo bo);

    /**
     * 创建研究任务（可指定是否需要 TradingAgents 深度研究，智能体分析页入口使用）。
     *
     * @param bo            创建表单
     * @param agentRequired 是否需要多智能体辩论（agent_required=1）
     * @return 任务主键
     */
    Long createTask(ResearchTaskBo bo, boolean agentRequired);

    /**
     * 取消任务（状态机 canTransitionTo(CANCELLED) 校验，写 cancel_reason）。
     *
     * @param pkId   任务主键
     * @param reason 取消原因（可空）
     */
    void cancelTask(Long pkId, String reason);

    /**
     * 手动重试（校验 RETRYABLE/FAILED 入口 + retry_count &lt; max_retry + 状态机转移；重试新建 run_no）。
     *
     * @param pkId 任务主键
     */
    void retryTask(Long pkId);

    /** Compatibility submit: never bypass prechecks, terminal states or the queue. */
    void submitTask(Long pkId);

    /**
     * 查询任务详情。
     *
     * @param pkId 任务主键
     * @return 详情 Vo；不存在返回 null
     */
    ResearchTaskVo queryTaskById(Long pkId);

    /**
     * 分页查询任务（列表不组装子对象，防 N+1；时间线走详情聚合）。
     *
     * @param status         状态筛选（可空）
     * @param taskType       类型筛选（可空）
     * @param researchPeriod 周期筛选（可空）
     * @param pageQuery      分页参数
     */
    PageResult<ResearchTaskVo> queryTaskPage(String status, String taskType, String researchPeriod, PageQuery pageQuery);

    /**
     * 时间线聚合查询（task + runs + 最近 invocation + agentRun 一次组装返回，详设文档 §2.1.3）。
     *
     * @param pkId 任务主键
     * @return 时间线聚合 Vo
     */
    TaskTimelineVo queryTimeline(Long pkId);
}
