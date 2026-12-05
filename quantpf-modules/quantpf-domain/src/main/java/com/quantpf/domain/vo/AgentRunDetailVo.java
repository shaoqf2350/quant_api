package com.quantpf.domain.vo;

import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.util.List;

/**
 * 多智能体运行详情聚合视图对象（《详设_2 落地指导》§2.1.3 详情页一次返回 / §3.2.2 智能体分析页）。
 * <p>run + 角色发言明细 + 任务信息 + 通知记录一次聚合返回，避免前端串行请求。</p>
 */
@Data
public class AgentRunDetailVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 运行记录 */
    private AgentRunVo run;

    /** 角色发言明细（按轮次+同轮顺序排列，原文保真） */
    private List<AgentDebateMessageVo> messages;

    /** 研究任务业务ID */
    private String taskCode;

    /** 研究任务状态 */
    private String taskStatus;

    /** 研究任务状态中文描述 */
    private String taskStatusText;

    /** 通知发送记录 */
    private List<ResearchNotifyRecordVo> notifyRecords;
}
