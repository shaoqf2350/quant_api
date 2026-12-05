package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchTaskRun;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究任务执行/重试记录视图对象（《详设_2 落地指导》§1.5-①）。
 */
@Data
@AutoMapper(target = ResearchTaskRun.class)
public class ResearchTaskRunVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 第几次执行（从1起） */
    private Integer runNo;

    /** Dify runId（SSE started 回填） */
    private String runId;

    /** 关联 quantpf_dify_invocation.pk_id */
    private Long invocationId;

    /** 运行状态 */
    private String status;

    /** 运行状态中文描述 */
    private String statusText;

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

    /** 执行路由中文描述 */
    private String executionRouteText;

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
