package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.CandidateHandoff;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 研究候选交接视图对象（《详设_2 落地指导》§1.5-⑭，详设2 §18.3/18.4，模块二→模块三）。
 */
@Data
@AutoMapper(target = CandidateHandoff.class)
public class CandidateHandoffVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 交接编码（雪花发号） */
    private String handoffCode;

    /** 研究卡 pk_id */
    private Long cardId;

    /** 研究卡版本 */
    private Integer cardVersion;

    /** 候选评估 pk_id */
    private Long candidateId;

    /** 研究方向 LONG/SHORT/NEUTRAL */
    private String direction;

    /** 研究方向中文描述 */
    private String directionText;

    /** 研究周期 SHORT/MEDIUM/LONG */
    private String researchPeriod;

    /** 研究周期中文描述 */
    private String researchPeriodText;

    /** 机会状态快照 */
    private String opportunityStatus;

    /** 机会状态中文描述 */
    private String opportunityStatusText;

    /** 研究分快照 */
    private BigDecimal researchScore;

    /** 事实/反方/条件/快照引用清单（JSON，只传引用不复制内容） */
    private String payloadRefs;

    /** 交接状态（详设2 §18.4 六态） */
    private String status;

    /** 交接状态中文描述 */
    private String statusText;

    /** 幂等键（重复交接返回原回执） */
    private String idempotencyKey;

    /** 关联ID */
    private String correlationId;

    /** 因果ID */
    private String causationId;

    /** 拒绝原因 */
    private String rejectReason;

    /** 模块三回执时间 */
    private LocalDateTime receiptAt;

    /** 交接有效期 */
    private LocalDateTime validUntil;

    /** ResearchCandidateReadyEvent 已发布标记 */
    private Integer eventPublished;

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
