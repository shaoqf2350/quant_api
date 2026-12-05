package com.quantpf.domain.enums;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 候选交接状态（《详设_2 落地指导》§1.5-⑭，详设2 §18.4 六态）。
 * <p>对应数据库列 {@code quantpf_candidate_handoff.status}。重复交接必须幂等
 * （同幂等键返回原回执）；交接时发现研究卡过期、事实失效或基础资格变化，
 * 置 HANDOFF_INVALIDATED 要求重新研究，无下游副作用（落地指导 §2.7-20）。</p>
 * <p>内置 EnumSet 转移表；已交接后基础事实失效可置 HANDOFF_INVALIDATED 要求复核，保留历史回执。</p>
 */
public enum HandoffStatus implements QuantDictEnum {

    HANDOFF_PENDING("待交接"),
    HANDOFF_VALIDATING("交接校验中"),
    HANDED_OFF("已交接"),
    HANDOFF_REJECTED("交接被拒"),
    HANDOFF_EXPIRED("交接过期"),
    HANDOFF_INVALIDATED("交接失效");

    private final String desc;

    /**
     * 合法转移表：已交接不代表研究永久有效，事实失效时机器状态必须阻断后续使用。
     */
    private static final Map<HandoffStatus, Set<HandoffStatus>> TRANSITIONS = Map.of(
        HANDOFF_PENDING, EnumSet.of(HANDOFF_VALIDATING, HANDOFF_EXPIRED, HANDOFF_INVALIDATED),
        HANDOFF_VALIDATING, EnumSet.of(HANDED_OFF, HANDOFF_REJECTED, HANDOFF_EXPIRED, HANDOFF_INVALIDATED),
        HANDED_OFF, EnumSet.of(HANDOFF_INVALIDATED),
        HANDOFF_REJECTED, EnumSet.noneOf(HandoffStatus.class),
        HANDOFF_EXPIRED, EnumSet.noneOf(HandoffStatus.class),
        HANDOFF_INVALIDATED, EnumSet.noneOf(HandoffStatus.class));

    HandoffStatus(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 当前状态的合法目标状态集合（只读视图，永不返回 null）。
     */
    public Set<HandoffStatus> allowedTransitions() {
        return Collections.unmodifiableSet(TRANSITIONS.getOrDefault(this, Collections.emptySet()));
    }

    /**
     * 判断能否从当前状态迁移到目标状态（防 null：目标为 null 一律非法）。
     */
    public boolean canTransitionTo(HandoffStatus target) {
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
        for (HandoffStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
