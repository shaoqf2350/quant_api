package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.AgentDebateMessage;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 多智能体角色发言明细视图对象（《详设_2 落地指导》§1.5-④，原文保真）。
 */
@Data
@AutoMapper(target = AgentDebateMessage.class)
public class AgentDebateMessageVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 运行记录主键（quantpf_agent_run.pk_id） */
    private Long agentRunPk;

    /** 辩论轮次 */
    private Integer roundNo;

    /** 角色编码 */
    private String roleCode;

    /** 角色编码中文描述 */
    private String roleCodeText;

    /** 立场 BULLISH/BEARISH/NEUTRAL */
    private String stance;

    /** 立场中文描述 */
    private String stanceText;

    /** 角色观点原文（不得被汇总层篡改） */
    private String content;

    /** 引用（JSON：materialRef+quote+version） */
    private String citations;

    /** 模型自报置信度（仅展示，禁止作概率/仓位依据） */
    private String confidenceRaw;

    /** Token 消耗 */
    private Integer tokensUsed;

    /** 模型名称 */
    private String modelName;

    /** 同轮内顺序 */
    private Integer createdOrder;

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
