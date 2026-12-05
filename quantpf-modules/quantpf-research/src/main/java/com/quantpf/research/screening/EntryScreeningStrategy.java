package com.quantpf.research.screening;

import com.quantpf.domain.enums.CandidateEntryType;

/**
 * 四入口筛选策略接口（《详设_2 落地指导》§2.1.2 策略模式 / §2.3 ScreeningOrchestrator）。
 *
 * <p>Spring 注入 {@code List<EntryScreeningStrategy>} 后按 {@link #entryType()} 建 EnumMap 路由，
 * 新增入口零改动编排器（开闭原则）。实现类继承 {@link AbstractEntryScreening} 获得统一骨架：
 * 加载范围 → 硬门禁 → 资产研究 → 评分 → 落库 → 回填运行统计。</p>
 *
 * @author QuantPF
 */
public interface EntryScreeningStrategy {

    /**
     * 本策略负责的候选入口（路由键，四入口之一，不得重复注册）。
     *
     * @return 候选入口枚举
     */
    CandidateEntryType entryType();

    /**
     * 执行一次完整筛选（同步执行体，由编排器在异步线程中调用）。
     *
     * <p>铁律：硬门禁先于评分；任一硬门禁失败即 REJECT+reason_code；缺失评分维度如实标记
     * unknown_or_missing_dimensions，不得给默认分；无合格候选时正常完成、计数为 0，严禁制造机会。</p>
     *
     * @param ctx 筛选上下文（已创建的 RUNNING 状态 ScreeningRun + 操作人）
     */
    void screen(ScreeningContext ctx);
}
