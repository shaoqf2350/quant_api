package com.quantpf.domain.event;

import lombok.Getter;

import java.io.Serial;

/**
 * 研究任务完成事件（《详设_2 落地指导》§2.1.2 观察者 / §1.5-⑯ 通知触发）。
 * <p>研究任务到达终态后由 Spring Boot 发布，驱动 TASK_COMPLETED 通知
 * （按 notify_channels 策略分发 SSE/EMAIL，逐条写 notify_record）及下游研究链推进。</p>
 */
@Getter
public class ResearchTaskCompletedEvent extends QuantDomainEvent {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 研究任务主键 */
    private final Long taskId;

    /** 研究任务业务ID */
    private final String taskCode;

    /** 任务终态状态码（ResearchTaskStatus 枚举名） */
    private final String status;

    public ResearchTaskCompletedEvent(Long taskId, String taskCode, String status) {
        super("research");
        this.taskId = taskId;
        this.taskCode = taskCode;
        this.status = status;
    }

    @Override
    public String getAggregateType() {
        return "ResearchTask";
    }

    @Override
    public String getAggregateId() {
        return String.valueOf(taskId);
    }
}
