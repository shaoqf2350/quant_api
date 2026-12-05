package com.quantpf.domain.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 条件式预测实体（《详设_2 落地指导》§1.5-⑧，详设2 §12.2，研究链预测层）。
 * <p>对应表 {@code quantpf_research_prediction}。概率只引用模块四验证域结果，
 * 样本不足时禁止伪精确概率（相关列必须为 NULL 且 status=INSUFFICIENT_SAMPLE）。</p>
 */
@Data
@TableName("quantpf_research_prediction")
public class ResearchPrediction implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    @TableId(value = "pk_id", type = IdType.INPUT)
    private Long pkId;

    /** 解释ID（quantpf_research_thesis.pk_id） */
    private Long thesisId;

    /** 研究方向 LONG/SHORT/NEUTRAL（非订单方向） */
    private String direction;

    /** 预测周期，如 20_TRADING_DAYS/3M/1Y */
    private String forecastHorizon;

    /** 成立条件（JSON） */
    private String conditions;

    /** 失效条件（JSON） */
    private String invalidatingConditions;

    /** 预期路径 */
    private String expectedPath;

    /** 概率状态 INSUFFICIENT_SAMPLE/PENDING_VALIDATION/VALIDATED */
    private String probabilityStatus;

    /** 仅引用模块四验证域结果（本模块不存自算概率） */
    private Long sampleResultRef;

    /** 样本数（引用验证域） */
    private Integer sampleCount;

    /** 置信区间（引用验证域） */
    private String confidenceInterval;

    /** 扣成本期望（引用验证域） */
    private String costAdjustedExpectation;

    /** 最大不利波动（引用验证域） */
    private String maxAdverseExcursion;

    /** 点时快照ID */
    private Long dataSnapshotId;

    /** 规则版本 */
    private String ruleVersion;

    /** 版本号 */
    private Integer version;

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
