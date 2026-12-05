package com.quantpf.domain.enums;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 研究任务状态（详设_2 §19.2 十四态 /《详设_2 落地指导》§1.4.1）。
 * <p>对应数据库列 {@code quantpf_research_task.status}。
 * 主链：CREATED→CONTEXT_PREPARED→QUEUED→RUNNING→DRAFT_RECEIVED→VALIDATING→RESEARCHING→COMPLETED；
 * 异常态：WAITING_FOR_INPUT/RETRYABLE/NEEDS_REVIEW/FAILED/CANCELLED/EXPIRED。</p>
 * <p>内置 EnumSet 转移表（表驱动状态机，落地指导 §2.1.2）：非法迁移由 StateTransitionGuard
 * 统一拦截抛 QPF-RESEARCH-0xx；终态 COMPLETED/FAILED/CANCELLED/EXPIRED 无出边。</p>
 */
public enum ResearchTaskStatus implements QuantDictEnum {

    CREATED("已创建"),
    CONTEXT_PREPARED("上下文已冻结"),
    QUEUED("排队中"),
    RUNNING("运行中"),
    DRAFT_RECEIVED("草稿已接收"),
    VALIDATING("校验中"),
    RESEARCHING("研究中"),
    COMPLETED("已完成"),
    WAITING_FOR_INPUT("等待输入"),
    RETRYABLE("可重试"),
    /** AI 草稿校验未通过或适配器不可用时转待人工复核，不判失败（详设_1 §10.4 / 详设_0 §5.7 降级语义） */
    NEEDS_REVIEW("待人工复核"),
    FAILED("失败"),
    CANCELLED("已取消"),
    EXPIRED("已过期");

    private final String desc;

    /**
     * 合法转移表（详设_2 §19.2；RUNNING 不含 TIMEOUT 出边——超时落 task_run 状态，任务态转 RETRYABLE/FAILED）。
     */
    private static final Map<ResearchTaskStatus, Set<ResearchTaskStatus>> TRANSITIONS = Map.ofEntries(
        Map.entry(CREATED, EnumSet.of(CONTEXT_PREPARED, WAITING_FOR_INPUT, FAILED, CANCELLED)),
        Map.entry(CONTEXT_PREPARED, EnumSet.of(QUEUED, FAILED, CANCELLED)),
        Map.entry(QUEUED, EnumSet.of(RUNNING, CANCELLED, EXPIRED)),
        Map.entry(RUNNING, EnumSet.of(DRAFT_RECEIVED, FAILED, RETRYABLE, CANCELLED)),
        Map.entry(DRAFT_RECEIVED, EnumSet.of(VALIDATING, FAILED)),
        Map.entry(VALIDATING, EnumSet.of(RESEARCHING, NEEDS_REVIEW, FAILED)),
        Map.entry(RESEARCHING, EnumSet.of(COMPLETED, NEEDS_REVIEW, FAILED)),
        Map.entry(RETRYABLE, EnumSet.of(QUEUED, FAILED)),
        Map.entry(NEEDS_REVIEW, EnumSet.of(RESEARCHING, FAILED, EXPIRED)),
        Map.entry(WAITING_FOR_INPUT, EnumSet.of(CONTEXT_PREPARED, EXPIRED, CANCELLED)),
        Map.entry(COMPLETED, EnumSet.noneOf(ResearchTaskStatus.class)),
        Map.entry(FAILED, EnumSet.noneOf(ResearchTaskStatus.class)),
        Map.entry(CANCELLED, EnumSet.noneOf(ResearchTaskStatus.class)),
        Map.entry(EXPIRED, EnumSet.noneOf(ResearchTaskStatus.class)));

    ResearchTaskStatus(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 当前状态的合法目标状态集合（只读视图，永不返回 null）。
     */
    public Set<ResearchTaskStatus> allowedTransitions() {
        return Collections.unmodifiableSet(TRANSITIONS.getOrDefault(this, Collections.emptySet()));
    }

    /**
     * 判断能否从当前状态迁移到目标状态（防 null：目标为 null 一律非法）。
     */
    public boolean canTransitionTo(ResearchTaskStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, Collections.emptySet()).contains(target);
    }

    /**
     * 是否为终态（无出边）。
     */
    public boolean isTerminal() {
        return TRANSITIONS.getOrDefault(this, Collections.emptySet()).isEmpty();
    }

    /**
     * 按编码取描述，未知值返回原始编码（防止空指针）。
     */
    public static String descOf(String code) {
        if (code == null) {
            return null;
        }
        for (ResearchTaskStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
