package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 多智能体角色发言明细实体（《详设_2 落地指导》§1.5-④，原文保真）。
 * <p>对应表 {@code quantpf_agent_debate_message}。只存 TA 原始角色输出，
 * 角色观点原文不得被汇总层篡改（详设0 §5.9.1 原则6）。</p>
 */
@Data
@TableName("quantpf_agent_debate_message")
public class AgentDebateMessage implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 运行记录主键（quantpf_agent_run.pk_id） */
    private Long agentRunPk;

    /** 辩论轮次 */
    private Integer roundNo;

    /** 角色编码 FUNDAMENTAL/MARKET/NEWS/SENTIMENT/BULL/BEAR/RISK_CONSERVATIVE/RISK_NEUTRAL/RISK_AGGRESSIVE/RESEARCH_MANAGER */
    private String roleCode;

    /** 立场 BULLISH/BEARISH/NEUTRAL */
    private String stance;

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
