package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究任务执行/重试记录实体（《详设_2 落地指导》§1.5-①）。
 * <p>对应表 {@code quantpf_research_task_run}。每次调用 Dify 前插入 run；
 * SSE workflow_started 回填 run_id；重试新建 run_no 不覆盖旧记录。</p>
 */
@Data
@TableName("quantpf_research_task_run")
public class ResearchTaskRun implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 研究任务ID（quantpf_research_task.pk_id） */
    private Long researchTaskId;

    /** 第几次执行（从1起） */
    private Integer runNo;

    /** Dify runId（SSE started 回填） */
    private String runId;

    /** 关联 quantpf_dify_invocation.pk_id */
    private Long invocationId;

    /** 运行状态 QUEUED/RUNNING/PARTIAL/SUCCEEDED/FAILED/CANCELLED/TIMEOUT */
    private String status;

    /** 开始时间 */
    private LocalDateTime startedAt;

    /** 结束时间 */
    private LocalDateTime finishedAt;

    /** 耗时（毫秒） */
    private Long durationMs;

    /** 错误码 */
    private String errorCode;

    /** 错误信息 */
    private String errorMessage;

    /** 重试来源 run pk_id */
    private Long retryOfRunId;

    /** 执行路由 DIFY_STANDARD/DIFY_FALLBACK_DIRECT */
    private String executionRoute;

    /** 创建人ID */
    private Long createBy;

    /** 创建时间 */
    private LocalDateTime createTime;

    /** 修改人ID */
    private Long updateBy;

    /** 修改时间 */
    private LocalDateTime updateTime;

    /** 备注 */
    private String remark;
}
