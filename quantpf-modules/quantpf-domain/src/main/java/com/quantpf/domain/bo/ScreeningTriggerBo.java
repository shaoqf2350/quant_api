package com.quantpf.domain.bo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.io.Serial;
import java.io.Serializable;

/**
 * 筛选触发业务对象（《详设_2 落地指导》§2.3 ScreeningOrchestrator / §2.7-14）。
 * <p>手动/定时/事件/复核触发新建 ScreeningRun：固定范围、规则版本与时点，
 * 重跑新建 Run 不覆写历史（只增不改）。</p>
 */
@Data
public class ScreeningTriggerBo implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    /** 候选入口（四入口之一）EVENT_NEWS/STOCK_FUNDAMENTAL/COMMODITY_SUPPLY_DEMAND/PRICE_VOLUME */
    @NotBlank(message = "候选入口不能为空")
    @Size(max = 32, message = "候选入口不能超过{max}个字符")
    private String entryType;

    /** 筛选范围（市场/行业/品种池 JSON；不传按入口默认范围） */
    private String assetScope;

    /** 触发来源 SCHEDULE_WEEKLY/SCHEDULE_DAILY/MANUAL/EVENT/REVALIDATION（不传默认 MANUAL） */
    @Size(max = 32, message = "触发来源不能超过{max}个字符")
    private String triggerSource;
}
