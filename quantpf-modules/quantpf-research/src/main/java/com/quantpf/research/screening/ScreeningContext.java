package com.quantpf.research.screening;

import com.quantpf.domain.entity.ScreeningRun;
import lombok.Getter;

/**
 * 筛选上下文（模板方法 {@link AbstractEntryScreening} 与各入口策略间传递的运行态数据）。
 *
 * <p>只承载「本次运行」的冻结信息：已落库的 RUNNING 状态 {@link ScreeningRun}
 * （含 run_code/entry_type/asset_scope/as_of_time/rule_version 等固定值）与触发操作人。
 * 运行统计由 {@link ScreeningRunRecorder} 在筛选结束后回填，不在上下文中累计。</p>
 *
 * @author QuantPF
 */
@Getter
public class ScreeningContext {

    /** 本次筛选运行（已落库，状态 RUNNING；只增不改） */
    private final ScreeningRun run;

    /** 触发操作人ID（异步线程无登录上下文，触发时捕获；可为 null=系统触发） */
    private final Long operatorId;

    public ScreeningContext(ScreeningRun run, Long operatorId) {
        this.run = run;
        this.operatorId = operatorId;
    }

    /** 运行主键（日志/关联用，防空便捷方法） */
    public Long runId() {
        return run == null ? null : run.getPkId();
    }

    /** 运行编码（日志用） */
    public String runCode() {
        return run == null ? null : run.getRunCode();
    }
}
