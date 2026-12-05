package com.quantpf.domain.vo;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 研究任务执行时间线聚合视图对象（《详设_2 落地指导》§1.7 run:progress / §2.1.3 详情页一次返回）。
 * <p>任务 + 历次执行/重试记录 + Dify 调用留痕 + 智能体运行一次聚合返回；
 * SSE 实时刷新进度，终态以 DB 为准。</p>
 */
@Data
public class TaskTimelineVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 研究任务 */
    private ResearchTaskVo task;

    /** 历次执行/重试记录（按 run_no 升序；重试新建不覆盖） */
    private List<ResearchTaskRunVo> runs;

    /** Dify 调用留痕（最近一次；未调用为 null） */
    private DifyInvocationVo invocation;

    /** 智能体运行记录（agent_required=1 时存在，否则为 null） */
    private AgentRunVo agentRun;
}
