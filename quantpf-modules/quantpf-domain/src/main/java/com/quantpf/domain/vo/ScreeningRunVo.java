package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ScreeningRun;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 筛选运行记录视图对象（《详设_2 落地指导》§1.5-⑩，详设2 §16.4，只增不改）。
 */
@Data
@AutoMapper(target = ScreeningRun.class)
public class ScreeningRunVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 运行编码（雪花发号） */
    private String runCode;

    /** 四入口之一 */
    private String entryType;

    /** 候选入口中文描述 */
    private String entryTypeText;

    /** 范围（市场/行业/品种池 JSON） */
    private String assetScope;

    /** 触发来源 SCHEDULE_WEEKLY/SCHEDULE_DAILY/MANUAL/EVENT/REVALIDATION */
    private String triggerSource;

    /** 触发来源中文描述 */
    private String triggerSourceText;

    /** 规则版本 */
    private String ruleVersion;

    /** 评分版本 */
    private String scoreVersion;

    /** 特征版本 */
    private String featureVersion;

    /** 数据快照ID（时点冻结） */
    private Long dataSnapshotId;

    /** 筛选时点 */
    private LocalDateTime asOfTime;

    /** 入选数 */
    private Integer candidateCount;

    /** 淘汰数 */
    private Integer rejectCount;

    /** 暂缓数 */
    private Integer deferCount;

    /** 运行状态 RUNNING/COMPLETED/FAILED/CANCELLED */
    private String status;

    /** 运行状态中文描述 */
    private String statusText;

    /** 开始时间 */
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
