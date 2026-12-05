package com.quantpf.domain.vo;

import io.github.linpeilie.annotations.AutoMapper;
import com.quantpf.domain.entity.ResearchPrediction;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 条件式预测视图对象（《详设_2 落地指导》§1.5-⑧，详设2 §12.2）。
 * <p>概率字段只引用模块四验证域结果；样本不足时界面显示「样本不足，无法验证」。</p>
 */
@Data
@AutoMapper(target = ResearchPrediction.class)
public class ResearchPredictionVo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 主键（雪花ID） */
    private Long pkId;

    /** 解释ID */
    private Long thesisId;

    /** 研究方向 LONG/SHORT/NEUTRAL（非订单方向） */
    private String direction;

    /** 研究方向中文描述 */
    private String directionText;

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

    /** 概率状态中文描述 */
    private String probabilityStatusText;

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
