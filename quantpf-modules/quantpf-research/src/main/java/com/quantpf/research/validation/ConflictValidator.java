package com.quantpf.research.validation;

import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.quantpf.domain.entity.ResearchClaim;
import com.quantpf.domain.enums.ClaimVerificationStatus;
import com.quantpf.domain.persistence.mapper.ResearchClaimMapper;
import com.quantpf.research.support.JsonSafe;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ⑥ 冲突校验器（《详设_2 代码落地指导文档》§2.7-13 前置：防止与已核验/已冲突事实矛盾升级）。
 *
 * <p>v1 简化规则：新主张 statement 与既有 claim 完全相同、且该既有记录已处于
 * CONFLICTED（来源冲突）状态 → 新草稿标 CONFLICTED 阻断（方向矛盾的全量语义比对二期实现）。
 * 查询按 statement IN 批量执行（上限 {@link #MAX_STATEMENTS} 条，防大 IN）。</p>
 *
 * @author QuantPF
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ConflictValidator implements DraftValidator {

    /** 单次冲突比对的 statement 上限（防大 IN，超出部分 log.warn 留待人工） */
    private static final int MAX_STATEMENTS = 50;

    private final ResearchClaimMapper claimMapper;

    @Override
    public int getOrder() {
        return 60;
    }

    @Override
    public String code() {
        return "CONFLICTED";
    }

    @Override
    public DraftValidationResult validate(DraftValidationContext ctx) {
        Set<String> statements = new LinkedHashSet<>();
        for (Map<String, Object> candidate : JsonSafe.listOfMaps(ctx.getOutputs().get("factCandidates"))) {
            String statement = JsonSafe.str(candidate, "statement");
            if (StrUtil.isNotBlank(statement)) {
                statements.add(statement.trim());
            }
        }
        if (ctx.getDraft() != null) {
            for (Map<String, Object> candidate : JsonSafe.listOfMaps(ctx.getDraft().getFactCandidates())) {
                String statement = JsonSafe.str(candidate, "statement");
                if (StrUtil.isNotBlank(statement)) {
                    statements.add(statement.trim());
                }
            }
        }
        if (statements.isEmpty()) {
            return DraftValidationResult.ok("无新主张陈述，跳过冲突校验");
        }
        if (statements.size() > MAX_STATEMENTS) {
            log.warn("冲突校验：主张数 {} 超过单次比对上限 {}，仅比对前 {} 条，taskId={}",
                statements.size(), MAX_STATEMENTS, MAX_STATEMENTS, ctx.getTask().getPkId());
        }
        List<String> batch = new ArrayList<>(statements).subList(0, Math.min(statements.size(), MAX_STATEMENTS));
        List<ResearchClaim> conflicted = claimMapper.selectList(new LambdaQueryWrapper<ResearchClaim>()
            .in(ResearchClaim::getStatement, batch)
            .eq(ResearchClaim::getVerificationStatus, ClaimVerificationStatus.CONFLICTED.name()));
        if (conflicted != null && !conflicted.isEmpty()) {
            ResearchClaim first = conflicted.get(0);
            return DraftValidationResult.fail(code(), StrUtil.format(
                "新主张与既有冲突事实完全相同（claimCode={}，状态={}），共 {} 条命中，须人工裁决后方可升级",
                first.getClaimCode(), ClaimVerificationStatus.descOf(first.getVerificationStatus()), conflicted.size()));
        }
        return DraftValidationResult.ok("无与既有冲突事实重复的主张");
    }
}
