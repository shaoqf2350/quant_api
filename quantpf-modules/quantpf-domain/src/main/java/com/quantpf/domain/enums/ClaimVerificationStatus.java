package com.quantpf.domain.enums;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * 事实主张核验状态（《详设_2 落地指导》§1.5-⑤，详设2 §11.3 六态）。
 * <p>对应数据库列 {@code quantpf_research_claim.verification_status}。
 * 状态流转不得由 Dify 直接执行，由 Spring Boot 的 ClaimVerificationService（唯一写入口）、
 * 规则和必要的人工审核推进；核验为 VERIFIED 前须满足详设2 §11.4 全部门禁。</p>
 * <p>内置 EnumSet 转移表（表驱动状态机，落地指导 §2.1.2）；INVALIDATED/EXPIRED 为终态。</p>
 */
public enum ClaimVerificationStatus implements QuantDictEnum {

    PENDING_VERIFICATION("待核验"),
    VERIFIED("已核验"),
    CONFLICTED("来源冲突"),
    REVISED("已修订"),
    INVALIDATED("已失效"),
    EXPIRED("已过期");

    private final String desc;

    /**
     * 合法转移表（详设2 §11.3；已核验事实被修订走 REVISED 并触发失效传播，旧版本不覆盖）。
     */
    private static final Map<ClaimVerificationStatus, Set<ClaimVerificationStatus>> TRANSITIONS = Map.of(
        PENDING_VERIFICATION, EnumSet.of(VERIFIED, CONFLICTED, REVISED, INVALIDATED, EXPIRED),
        CONFLICTED, EnumSet.of(VERIFIED, REVISED, INVALIDATED, EXPIRED),
        VERIFIED, EnumSet.of(CONFLICTED, REVISED, INVALIDATED, EXPIRED),
        REVISED, EnumSet.of(PENDING_VERIFICATION, VERIFIED, INVALIDATED, EXPIRED),
        INVALIDATED, EnumSet.noneOf(ClaimVerificationStatus.class),
        EXPIRED, EnumSet.noneOf(ClaimVerificationStatus.class));

    ClaimVerificationStatus(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return desc;
    }

    /**
     * 当前状态的合法目标状态集合（只读视图，永不返回 null）。
     */
    public Set<ClaimVerificationStatus> allowedTransitions() {
        return Collections.unmodifiableSet(TRANSITIONS.getOrDefault(this, Collections.emptySet()));
    }

    /**
     * 判断能否从当前状态迁移到目标状态（防 null：目标为 null 一律非法）。
     */
    public boolean canTransitionTo(ClaimVerificationStatus target) {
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
        for (ClaimVerificationStatus item : values()) {
            if (item.name().equals(code)) {
                return item.desc;
            }
        }
        return code;
    }
}
