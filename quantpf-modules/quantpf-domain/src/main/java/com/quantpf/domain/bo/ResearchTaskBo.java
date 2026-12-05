package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 研究任务业务对象（创建表单，《详设_1 §10.2》/《详设_2 落地指导》§1.4.1）。
 * <p>引导式快捷输入≤3项（对象+问题+周期）；创建前 8 项检查由服务层执行（详设2 §8.3）。</p>
 */
@Data
public class ResearchTaskBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 研究材料ID集合（逗号分隔） */
    private String materialIds;

    /** 标的/合约/现货引用 */
    private String subjectRefs;

    /** 标的/合约引用（模块一身份ID，逗号分隔） */
    @Size(max = 1000, message = "标的/合约引用不能超过{max}个字符")
    private String instrumentRefs;

    /** 任务类型 */
    @NotBlank(message = "任务类型不能为空")
    @Size(max = 32, message = "任务类型不能超过{max}个字符")
    private String taskType;

    /** 研究问题（引导式输入≤3项之一） */
    @Size(max = 500, message = "研究问题不能超过{max}个字符")
    private String researchQuestion;

    /** 研究周期 SHORT/MEDIUM/LONG（详设2 §4.4） */
    @Size(max = 16, message = "研究周期不能超过{max}个字符")
    private String researchPeriod;

    /** 候选入口 EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME */
    @Size(max = 32, message = "候选入口不能超过{max}个字符")
    private String entryType;

    /** 资产类型 STOCK/FUTURES/SPOT */
    @Size(max = 16, message = "资产类型不能超过{max}个字符")
    private String assetType;

    /** 点时快照ID */
    private Long snapshotId;

    /** 行情/量价特征快照ID引用 */
    @Size(max = 500, message = "快照引用不能超过{max}个字符")
    private String snapshotRefs;

    /** Dify Workflow 版本 */
    private String workflowVersion;

    /** Prompt 版本 */
    private String promptVersion;

    /** 通知渠道 SSE,EMAIL（逗号分隔） */
    @Size(max = 64, message = "通知渠道不能超过{max}个字符")
    private String notifyChannels;

    /** 队列优先级（小者先，默认5） */
    private Integer priority;

    /** 幂等键（不传则自动生成） */
    private String idempotencyKey;
}
