package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 筛选运行记录实体（《详设_2 落地指导》§1.5-⑩，详设2 §16.4，只增不改）。
 * <p>对应表 {@code quantpf_screening_run}。固定范围/规则版本/时点；重跑新建 Run，不覆写历史。</p>
 */
@Data
@TableName("quantpf_screening_run")
public class ScreeningRun implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 运行编码（雪花发号） */
    private String runCode;

    /** 四入口之一 EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME */
    private String entryType;

    /** 范围（市场/行业/品种池 JSON） */
    private String assetScope;

    /** 触发来源 SCHEDULE_WEEKLY/SCHEDULE_DAILY/MANUAL/EVENT/REVALIDATION */
    private String triggerSource;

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
