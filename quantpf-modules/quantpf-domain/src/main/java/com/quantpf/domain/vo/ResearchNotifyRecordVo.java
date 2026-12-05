package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchNotifyRecord;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 研究通知发送记录视图对象（《详设_2 落地指导》§1.5-⑯，决策 J3）。
 */
@Data
@AutoMapper(target = ResearchNotifyRecord.class)
public class ResearchNotifyRecordVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 业务类型 TASK_COMPLETED/REVIEW_PENDING/HANDOFF_REJECTED/BRIEF_PUBLISHED/FACT_REVISED/CARD_EXPIRING */
    private String bizType;

    /** 业务类型中文描述 */
    private String bizTypeText;

    /** 业务对象 pk（task/card/handoff/brief…） */
    private Long bizId;

    /** 通知渠道 SSE/EMAIL */
    private String channel;

    /** 通知渠道中文描述 */
    private String channelText;

    /** 接收人（sys_user.user_id） */
    private Long receiverId;

    /** 通知标题 */
    private String title;

    /** 内容摘要（脱敏） */
    private String contentSummary;

    /** 跳转路由或消息ID */
    private String contentRef;

    /** 发送状态 PENDING/SENT/FAILED/SKIPPED */
    private String sendStatus;

    /** 发送状态中文描述 */
    private String sendStatusText;

    /** 失败原因 */
    private String errorMessage;

    /** 发送时间 */
    private LocalDateTime sentAt;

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
