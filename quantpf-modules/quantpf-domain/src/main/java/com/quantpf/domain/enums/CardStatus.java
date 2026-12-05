package com.quantpf.domain.enums;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 研究决策卡状态（《详设_2 落地指导》§1.5-⑫，详设2 §17.2 七态）。
 * <p>对应数据库列 {@code quantpf_research_card.research_status}。
 * 审核动作经 ReviewCommand 统一入口（CardReviewService，理由必填 + target_version 乐观锁）；
 * 结论/候选状态变化生成新版本卡片，不覆盖历史（详设2 §19.5 版本原则）。</p>
 * <p>内置 EnumSet 转移表（表驱动状态机，落地指导 §2.1.2）；REJECTED/EXPIRED/INVALIDATED 为终态。</p>
 */
public enum CardStatus implements QuantDictEnum {

    DRAFT("草稿"),
    PENDING_REVIEW("待审核"),
    APPROVED("已批准"),
    REJECTED("已否决"),
    DEFERRED("已暂缓"),
    EXPIRED("已过期"),
    INVALIDATED("已失效");

    private final String desc;

    /**
     * 合法转移表（DEFER 设复核时间/条件，到期复审可确认/否决；APPROVED 仅可走向过期/失效，
     * 事实修订触发的重研走新版本卡片而非回退当前版本）。
     */
    private static final Map<CardStatus, Set<CardStatus>> TRANSITIONS = Map.of(
        DRAFT, EnumSet.of(PENDING_REVIEW, EXPIRED, INVALIDATED),
        PENDING_REVIEW, EnumSet.of(APPROVED, REJECTED, DEFERRED, EXPIRED, INVALIDATED),
        APPROVED, EnumSet.of(EXPIRED, INVALIDATED),
        DEFERRED, EnumSet.of(PENDING_REVIEW, APPROVED, REJECTED, EXPIRED, INVALIDATED),
        REJECTED, EnumSet.noneOf(CardStatus.class),
        EXPIRED, EnumSet.noneOf(CardStatus.class),
        INVALIDATED, EnumSet.noneOf(CardStatus.class));

    CardStatus(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 当前状态的合法目标状态集合（只读视图，永不返回 null）。
     */
    public Set<CardStatus> allowedTransitions() {
        return Collections.unmodifiableSet(TRANSITIONS.getOrDefault(this, Collections.emptySet()));
    }

    /**
     * 判断能否从当前状态迁移到目标状态（防 null：目标为 null 一律非法）。
     */
    public boolean canTransitionTo(CardStatus target) {
        if (target == null) {
            return false;
        }
        return TRANSITIONS.getOrDefault(this, Collections.emptySet()).contains(target);
    }

    /**
     * 按编码取描述，未知值返回原始编码（防止空指针）。
     */
    public static String descOf(String code) {
        if (code == null) {
            return null;
        }
        for (CardStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
