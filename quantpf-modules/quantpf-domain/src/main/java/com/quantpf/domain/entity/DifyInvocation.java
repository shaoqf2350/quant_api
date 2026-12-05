package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * Dify 调用留痕实体（《详设_2 落地指导》§1.5-②，详设0 §5.10.2：先持久化后调用）。
 * <p>对应表 {@code quantpf_dify_invocation}。高频日志表不建 FK；
 * 关联链断环时输出永久停留 AI_DRAFT（详设0 §5.11）。</p>
 */
@Data
@TableName("quantpf_dify_invocation")
public class DifyInvocation implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 本地调用ID（先于 Dify 调用生成） */
    private String invocationId;

    /** 请求ID（全链路关联） */
    private String requestId;

    /** 幂等键 */
    private String idempotencyKey;

    /** 研究任务ID */
    private Long researchTaskId;

    /** 任务类型 */
    private String taskType;

    /** Dify 应用类型 workflow/agent/chatflow */
    private String difyAppType;

    /** Workflow 名称（映射配置键） */
    private String workflowName;

    /** Workflow 版本 */
    private String workflowVersion;

    /** Prompt 版本 */
    private String promptVersion;

    /** 输出 Schema 版本 */
    private String schemaVersion;

    /** 输入 Envelope SHA-256（防篡改比对） */
    private String inputsHash;

    /** 脱敏后的输入上下文（JSON） */
    private String inputsEnvelope;

    /** Dify runId */
    private String difyRunId;

    /** 调用状态 INITIATED/STREAMING/FINISHED/ERROR/TIMEOUT */
    private String status;

    /** HTTP 状态码 */
    private Integer httpStatus;

    /** 错误码 */
    private String errorCode;

    /** 错误响应体（截断保存） */
    private String errorBody;

    /** Token 消耗 */
    private Integer tokensUsed;

    /** 耗时（毫秒） */
    private Long durationMs;

    /** SSE 事件数 */
    private Integer sseEventCount;

    /** 发起时间 */
    private LocalDateTime startedAt;

    /** 结束时间 */
    private LocalDateTime finishedAt;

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
